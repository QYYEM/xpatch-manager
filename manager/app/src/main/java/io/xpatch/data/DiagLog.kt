package io.xpatch.data

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

object DiagLog {

    private val lock = Any()
    private var settingsStore: SettingsStore? = null
    private var buffer: ByteBuffer? = null
    private var head = 0
    private var consecutiveFailures = 0

    fun install(context: Context) {
        synchronized(lock) {
            if (buffer != null) return
            val store = SettingsStore(context)
            settingsStore = store
            var mapped: ByteBuffer? = null
            runCatching {
                val dir = File(context.noBackupFilesDir, CRASH_DIR).apply { mkdirs() }
                val file = File(dir, FILE_NAME)
                val fresh = !file.isFile || file.length() != FILE_SIZE.toLong()
                RandomAccessFile(file, "rw").use { raf ->
                    if (raf.length() != FILE_SIZE.toLong()) {
                        raf.setLength(FILE_SIZE.toLong())
                    }
                    mapped = raf.channel.map(FileChannel.MapMode.READ_WRITE, 0L, FILE_SIZE.toLong())
                }
                mapped?.order(ByteOrder.LITTLE_ENDIAN)
                if (fresh) {
                    mapped?.put(MAGIC.toByteArray(Charsets.US_ASCII))
                    mapped?.putInt(VERSION)
                    mapped?.putInt(CAPACITY)
                    mapped?.putInt(ENTRY_SIZE)
                    mapped?.putInt(0)
                    mapped?.putInt(0)
                } else {
                    val stored = mapped?.getInt(HEAD_OFFSET) ?: 0
                    head = if (stored in 0 until CAPACITY) stored else 0
                }
            }
            buffer = mapped
            if (mapped != null) store.setDiagLogUnwritable(false)
        }
    }

    fun add(kind: Int, code: Int): Boolean = synchronized(lock) {
        val target = buffer
        if (target == null) {
            recordFailure()
            false
        } else {
            val ok = runCatching {
                val offset = HEADER_SIZE + head * ENTRY_SIZE
                target.position(offset)
                target.putLong(System.currentTimeMillis())
                target.putInt(kind)
                target.putInt(code)
                target.putLong(0L)
                head = (head + 1) % CAPACITY
                target.putInt(HEAD_OFFSET, head)
            }.isSuccess
            if (ok) consecutiveFailures = 0 else recordFailure()
            ok
        }
    }

    private fun recordFailure() {
        consecutiveFailures++
        if (consecutiveFailures >= FAILURE_LIMIT) {
            settingsStore?.setDiagLogUnwritable(true)
        }
    }

    private const val CRASH_DIR = "crash"
    private const val FILE_NAME = "breadcrumb.bin"
    private const val MAGIC = "XPB1"
    private const val VERSION = 1
    private const val CAPACITY = 512
    private const val ENTRY_SIZE = 24
    private const val HEADER_SIZE = 32
    private const val HEAD_OFFSET = 16
    private const val FILE_SIZE = 32 * 1024
    private const val FAILURE_LIMIT = 3
}
