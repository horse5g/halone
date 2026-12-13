package dev.halone.glasses.drivers.viture

import dev.halone.glasses.api.*
import dev.halone.glasses.transport.HidTransportProvider
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class VitureDriverTest : GlassesDriverContract() {
    private var signal = 0x41
    private var closed = 0
    private var opened = 0
    private val fake = object : Carina {
        override fun open(pid: Int, fd: Int, position: Boolean): Long {
            assertEquals(0x1101, pid)
            assertEquals(17, fd)
            assertFalse(position)
            opened++
            return 42L
        }
        override fun close(id: Long) { closed++ }
        override fun pose(id: Long, out: FloatArray): Int {
            out[3] = 0.70710677f
            out[5] = 0.70710677f
            return 0
        }
        override fun mode(id: Long) = signal
        override fun setMode(id: Long, mode: Int): Int { signal = mode; return 0 }
        override fun maxBrightness(id: Long) = 8
        override fun brightness(id: Long) = 5
        override fun setBrightness(id: Long, level: Int) = 0
        override fun firmware(id: Long): String? = null
    }
    override fun driver(): GlassesDriver = VitureDriver { fake }
    override fun knownIdentity() = UsbIdentity(0x35ca, 0x1101)
    private fun usb(fd: Int?) = object : HidTransportProvider {
        override fun usbFileDescriptor() = fd
        override fun open(interfaceId: Int): Nothing = error("Must not claim HID")
    }
    override fun transportsFor(match: DriverMatch): HidTransportProvider = usb(17)
    private fun connect() = driver().connect(driver().probe(knownIdentity())!!, usb(17)).getOrThrow()

    @Test fun onlyUltraProducts() {
        assertTrue(driver().probe(UsbIdentity(0x35ca, 0x1104))!!.transports.nativeUsb)
        assertNull(driver().probe(UsbIdentity(0x35ca, 0x1019)))
        assertNull(driver().probe(UsbIdentity(0x0c45, 0x636b)))
    }

    @Test fun noPermissionNeverOpensSdk() {
        for (fd in listOf(null, -1)) {
            assertTrue(driver().connect(driver().probe(knownIdentity())!!, usb(fd)).isFailure)
        }
        assertEquals(0, opened)
    }

    @Test fun fullSbsAndRestore() {
        val device = connect()
        val display = device.display!!
        device.use {
            val mode = display.modeFor(60, true)!!
            assertEquals(3840, mode.frameWidth)
            assertEquals(1200, mode.frameHeight)
            assertFalse(mode.verified)
            display.setMode(mode).getOrThrow()
            assertEquals(0x42, signal)
            assertEquals(mode, display.currentMode().getOrThrow())
            assertTrue(device.brightness!!.set(9).isFailure)
        }
        device.close()
        assertEquals(0x41, signal)
        assertEquals(1, closed)
        assertTrue(display.currentMode().isFailure)
    }

    @Test fun rejectsInvalidPosesAndPublishesTimedYaw() {
        assertNull(orientation(FloatArray(7)))
        assertNull(orientation(FloatArray(7) { Float.NaN }))
        val samples = LinkedBlockingQueue<TrackingSample>()
        connect().use {
            it.tracking.start { sample -> samples.add(sample) }
            val first = samples.poll(2, TimeUnit.SECONDS) as TrackingSample.Oriented
            val second = samples.poll(2, TimeUnit.SECONDS) as TrackingSample.Oriented
            it.tracking.stop()
            assertTrue(second.timestampNs > first.timestampNs)
            assertEquals(0.7071f, first.orientation.w, 0.001f)
            assertEquals(0.7071f, first.orientation.y, 0.001f)
            assertNull(first.angularVelocity)
        }
    }
}
