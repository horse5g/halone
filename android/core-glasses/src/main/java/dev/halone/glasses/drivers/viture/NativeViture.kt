package dev.halone.glasses.drivers.viture

internal interface Carina {
    fun open(pid: Int, fd: Int, position: Boolean): Long
    fun close(id: Long)
    fun pose(id: Long, out: FloatArray): Int
    fun mode(id: Long): Int
    fun setMode(id: Long, mode: Int): Int
    fun maxBrightness(id: Long): Int
    fun brightness(id: Long): Int
    fun setBrightness(id: Long, level: Int): Int
    fun firmware(id: Long): String?
}

internal object NativeViture : Carina {
    init { System.loadLibrary("halone_viture") }

    external override fun open(pid: Int, fd: Int, position: Boolean): Long
    external override fun close(id: Long)
    external override fun pose(id: Long, out: FloatArray): Int
    external override fun mode(id: Long): Int
    external override fun setMode(id: Long, mode: Int): Int
    external override fun maxBrightness(id: Long): Int
    external override fun brightness(id: Long): Int
    external override fun setBrightness(id: Long, level: Int): Int
    external override fun firmware(id: Long): String?
}
