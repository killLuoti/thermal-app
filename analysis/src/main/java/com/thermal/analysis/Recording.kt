package com.thermal.analysis

import com.thermal.core.ThermalFrame
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

private const val MAGIC = "THREC1"

/**
 * 热成像原始数据录像。文件格式（大端 DataOutputStream）：
 *   magic "THREC1"
 *   重复帧: [timestampMs: long][width: int][height: int]
 *           [minTemp: float][maxTemp: float][centerTemp: float]
 *           [yLen: int][y bytes]
 * 保存的是原始 Y 平面与帧级温度，回放时可重新计算任何测温/AI 结果（不依赖调色板）。
 */
class ThermalRecorder(private val file: File) : Closeable {
    private val out = DataOutputStream(BufferedOutputStream(FileOutputStream(file)))
    private var count = 0
    private var closed = false

    init {
        out.write(MAGIC.toByteArray(Charsets.US_ASCII))
    }

    val framesWritten: Int
        get() = count

    fun add(frame: ThermalFrame, timestampMs: Long = System.currentTimeMillis()) {
        if (closed) return
        out.writeLong(timestampMs)
        out.writeInt(frame.width)
        out.writeInt(frame.height)
        out.writeFloat(frame.minTemp)
        out.writeFloat(frame.maxTemp)
        out.writeFloat(frame.centerTemp)
        out.writeInt(frame.y.size)
        out.write(frame.y)
        count++
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { out.flush() }
        runCatching { out.close() }
    }
}

class ThermalRecordingReader(private val file: File) : Closeable {
    private val inp = DataInputStream(BufferedInputStream(FileInputStream(file)))
    private var ended = false

    init {
        val magic = ByteArray(MAGIC.length)
        inp.readFully(magic)
        require(String(magic, Charsets.US_ASCII) == MAGIC) { "not a THREC1 recording" }
    }

    /** 读取下一帧；EOF 返回 null。 */
    fun next(): ThermalFrame? {
        if (ended) return null
        return try {
            val ts = inp.readLong()
            val w = inp.readInt()
            val h = inp.readInt()
            val minT = inp.readFloat()
            val maxT = inp.readFloat()
            val centerT = inp.readFloat()
            val yLen = inp.readInt()
            require(yLen in 0..(64 * 1024 * 1024)) { "bad frame size $yLen" }
            val y = ByteArray(yLen)
            inp.readFully(y)
            ThermalFrame(
                width = w, height = h, y = y, timestamp = ts,
                maxTemp = maxT, minTemp = minT, centerTemp = centerT
            )
        } catch (e: EOFException) {
            ended = true
            null
        }
    }

    fun readAll(): List<ThermalFrame> {
        val out = ArrayList<ThermalFrame>()
        while (true) {
            val f = next() ?: break
            out.add(f)
        }
        return out
    }

    override fun close() {
        runCatching { inp.close() }
    }

    companion object {
        /** 读取文件头计数帧数（用于列表展示）；出错返回 0。 */
        fun frameCount(file: File): Int = runCatching {
            ThermalRecordingReader(file).use { it.readAll().size }
        }.getOrDefault(0)
    }
}
