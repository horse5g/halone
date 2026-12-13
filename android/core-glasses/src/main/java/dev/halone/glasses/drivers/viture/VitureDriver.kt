package dev.halone.glasses.drivers.viture

import dev.halone.glasses.api.*
import dev.halone.glasses.math.Quaternion
import dev.halone.glasses.transport.HidTransportProvider
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.locks.LockSupport

internal class VitureDriver(private val sdk: () -> Carina = { NativeViture }) : GlassesDriver {
    override val id = "viture"
    override val supportedDevices = "VITURE Luma Ultra (experimental)"

    override fun probe(identity: UsbIdentity): DriverMatch? {
        if (identity.vendorId != 0x35ca || identity.productId !in listOf(0x1101, 0x1104)) return null
        return DriverMatch(
            DeviceInfo("VITURE", "Luma Ultra", id),
            Optics(52f, 1920, 1200, imuRateHz = 120, eyeAspect = 1.6f),
            TransportRequest(nativeUsb = true),
            tag = identity.productId,
        )
    }

    override fun connect(match: DriverMatch, transports: HidTransportProvider) = runCatching<GlassesDevice> {
        val fd = transports.usbFileDescriptor()?.takeIf { it >= 0 }
            ?: error("VITURE requires a permissioned USB connection")
        val api = sdk()
        val handle = api.open(match.tag as Int, fd, false)
        check(handle != 0L) { "VITURE could not open the USB device" }
        try {
            VitureSession(match, api, handle)
        } catch (failure: Throwable) {
            api.close(handle)
            throw failure
        }
    }
}

// SDK OpenGL layout is [px, py, pz, qw, qx, qy, qz].
internal fun orientation(data: FloatArray): Quaternion? {
    val q = Quaternion(data[3], data[4], data[5], data[6])
    val norm2 = q.w*q.w + q.x*q.x + q.y*q.y + q.z*q.z
    return if (norm2 in 0.8f..1.2f) q.normalized() else null
}

private class VitureSession(
    match: DriverMatch,
    private val api: Carina,
    private val handle: Long,
) : GlassesDevice, TrackingSource {
    private val lock = Any()
    private var closed = false
    @Volatile private var worker: Thread? = null
    private val listeners = CopyOnWriteArraySet<DeviceEventListener>()
    override val info = match.info.copy(firmware = api.firmware(handle))
    override val optics = match.optics
    override val displayNameHints = listOf("VITURE", "Luma Ultra")
    override val tracking get() = this
    override val providesOrientation = true
    override val providesPosition = false
    override fun addEventListener(listener: DeviceEventListener) { listeners.add(listener) }
    override fun removeEventListener(listener: DeviceEventListener) { listeners.remove(listener) }

    private fun <T> access(block: () -> T) = synchronized(lock) {
        check(!closed) { "VITURE disconnected" }
        block()
    }

    private val original = api.mode(handle)
    private var switched = false
    override val display = object : DisplayControl {
        // Carina bypass codes differ from the Gen2 native mode table.
        val modes = buildMap<Int, DisplayMode> {
            for ((base, height) in listOf(0x30 to 1080, 0x40 to 1200)) {
                fun add(code: Int, hz: Int, stereo: Boolean) {
                    val width = if (stereo) 3840 else 1920
                    val layout = if (stereo) StereoLayout.FULL_SBS else StereoLayout.MONO
                    put(base + code, DisplayMode("viture-$width-$height-$hz", layout, width, height, hz.toFloat()))
                }
                add(1, 60, false)
                add(2, 60, true)
                add(3, 90, false)
                add(4, 120, false)
                add(5, 90, true)
            }
        }
        override val supportedModes = modes.values.toList()
        override val modeChangeRecreatesDisplay = true
        override fun currentMode() = runCatching {
            access { modes[api.mode(handle)] ?: error("Unknown VITURE display mode") }
        }
        override fun setMode(mode: DisplayMode) = runCatching {
            access {
                val code = modes.entries.first { it.value == mode }.key
                check(original in modes) { "Cannot restore unknown initial mode $original" }
                val result = api.setMode(handle, code)
                check(result == 0) { "VITURE rejected $mode ($result)" }
                switched = code != original
            }
        }
    }

    override val brightness = api.maxBrightness(handle).takeIf { it > 0 }?.let { maximum ->
        object : BrightnessControl {
            override val range = 0..maximum
            override fun current() = runCatching {
                access { api.brightness(handle).also { check(it in range) } }
            }
            override fun set(level: Int) = runCatching {
                require(level in range)
                access { check(api.setBrightness(handle, level) == 0) }
            }
        }
    }

    override fun start(sink: TrackingSink) = access {
        check(worker == null) { "Tracking already started" }
        worker = Thread({ poll(sink) }, "VITURE-Carina")
        worker!!.start()
    }

    private fun poll(sink: TrackingSink) {
        val self = Thread.currentThread()
        val data = FloatArray(7)
        var last = System.nanoTime()
        while (worker === self) {
            val status = synchronized(lock) {
                if (closed || worker !== self) return
                api.pose(handle, data)
            }
            val now = System.nanoTime()
            val q = if (status == 0) orientation(data) else null
            if (q != null && now > last && worker === self) {
                sink.onSample(TrackingSample.Oriented(now, q))
                last = now
            } else if (now - last > 5_000_000_000L && worker === self) {
                listeners.forEach { it.onEvent(DeviceEvent.Disconnected("Carina pose timeout (status $status)")) }
                return
            }
            LockSupport.parkNanos(8_333_333L - (System.nanoTime() - now))
        }
    }

    override fun stop() {
        val old = synchronized(lock) { worker.also { worker = null } } ?: return
        LockSupport.unpark(old)
        if (old !== Thread.currentThread()) old.join()
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        try {
            stop()
            if (switched) api.setMode(handle, original)
        } finally {
            api.close(handle)
            listeners.clear()
        }
    }
}
