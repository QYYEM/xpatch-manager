package io.xpatch.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

object XpcrParser {
    const val HEADER_SIZE = 144
    const val FRAME_SIZE = 28
    const val MAP_SIZE = 48
    const val MODULE_SIZE = 85
    const val CRUMB_SIZE = 19
    const val FOOTER_SIZE = 8

    const val MAX_FRAMES = 64
    const val MAX_MAPS = 128
    const val MAX_MODULES = 16
    const val MAX_CRUMBS = 64

    const val UNMAPPED: Long = 0xFFFFL
    const val MAX_RECORD = 16384

    private val MAGIC = byteArrayOf('X'.code.toByte(), 'P'.code.toByte(), 'C'.code.toByte(), 'R'.code.toByte())

    fun parse(bytes: ByteArray, path: String): CrashReport = runCatching {
        parseInternal(bytes, path)
    }.getOrElse { error ->
        CrashReport.Unreadable(path, error.message?.take(120) ?: error.javaClass.simpleName)
    }

    private fun parseInternal(bytes: ByteArray, path: String): CrashReport {
        if (bytes.size < HEADER_SIZE + FOOTER_SIZE) {
            return CrashReport.Unreadable(path, "record too short")
        }
        for (index in MAGIC.indices) {
            if (bytes[index] != MAGIC[index]) return CrashReport.Unreadable(path, "bad magic")
        }

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(MAGIC.size)
        val version = u16(buffer)
        val abi = u8(buffer)
        val ptrWidth = u8(buffer)
        val flags = u32(buffer)
        val pid = u32(buffer)
        val uid = u32(buffer)
        val tid = u32(buffer)
        val sdkInt = u32(buffer)
        val timeMillis = buffer.long
        val signal = u32(buffer)
        val sigCode = u32(buffer)
        val faultAddr = buffer.long
        val processBytes = ByteArray(64).also { buffer.get(it) }
        val threadNameBytes = ByteArray(16).also { buffer.get(it) }
        val framesLen = u16(buffer)
        val mapsLen = u16(buffer)
        val modulesLen = u16(buffer)
        val crumbsLen = u16(buffer)
        val recordSizeLong = u32(buffer)

        if (version != 1) return CrashReport.Unreadable(path, "unsupported version")
        if (framesLen > MAX_FRAMES) return CrashReport.Unreadable(path, "frames_len overflow")
        if (mapsLen > MAX_MAPS) return CrashReport.Unreadable(path, "maps_len overflow")
        if (modulesLen > MAX_MODULES) return CrashReport.Unreadable(path, "modules_len overflow")
        if (crumbsLen > MAX_CRUMBS) return CrashReport.Unreadable(path, "crumbs_len overflow")
        if (recordSizeLong > MAX_RECORD.toLong()) return CrashReport.Unreadable(path, "record too large")
        if (recordSizeLong < (HEADER_SIZE + FOOTER_SIZE).toLong()) {
            return CrashReport.Unreadable(path, "record too short")
        }
        if (recordSizeLong > bytes.size.toLong()) return CrashReport.Unreadable(path, "record truncated")

        val expected = HEADER_SIZE.toLong() +
            framesLen.toLong() * FRAME_SIZE.toLong() +
            mapsLen.toLong() * MAP_SIZE.toLong() +
            modulesLen.toLong() * MODULE_SIZE.toLong() +
            crumbsLen.toLong() * CRUMB_SIZE.toLong() +
            FOOTER_SIZE.toLong()
        if (expected != recordSizeLong) return CrashReport.Unreadable(path, "section size mismatch")

        val recordSize = recordSizeLong.toInt()
        val crcAt = recordSize - FOOTER_SIZE
        val crc = CRC32()
        crc.update(bytes, 0, crcAt)
        val expectedCrc = u32At(bytes, crcAt)
        if (crc.value != expectedCrc) return CrashReport.Unreadable(path, "crc mismatch")
        val truncated = bytes[crcAt + 4] != 0.toByte()

        val frames = ArrayList<XpcrFrame>(framesLen)
        repeat(framesLen) {
            frames += XpcrFrame(
                pc = buffer.long,
                sp = buffer.long,
                fp = buffer.long,
                mapIndex = u32(buffer),
            )
        }
        val maps = ArrayList<XpcrMap>(mapsLen)
        repeat(mapsLen) {
            val start = buffer.long
            val end = buffer.long
            val offsetValue = buffer.long
            val moduleId = u32(buffer)
            val buildId = ByteArray(20).also { buffer.get(it) }
            maps += XpcrMap(start, end, offsetValue, moduleId, buildId)
        }
        val modules = ArrayList<XpcrModule>(modulesLen)
        repeat(modulesLen) {
            val id = u32(buffer)
            val kind = u8(buffer)
            val packageBytes = ByteArray(64).also { buffer.get(it) }
            val versionCode = buffer.long
            val fingerprint = buffer.long
            modules += XpcrModule(id, kind, stringOf(packageBytes), versionCode, fingerprint)
        }
        val crumbs = ArrayList<XpcrCrumb>(crumbsLen)
        repeat(crumbsLen) {
            val crumbTime = buffer.long
            val kind = u8(buffer)
            val code = u16(buffer)
            val payload = buffer.long
            crumbs += XpcrCrumb(crumbTime, kind, code, payload)
        }

        val resolved = frames.map { frame ->
            if (frame.mapIndex == UNMAPPED) {
                ResolvedFrame(frame.pc, false, 0L, 0, "", 0L, 0L, frame.pc)
            } else {
                if (frame.mapIndex >= mapsLen.toLong()) {
                    return CrashReport.Unreadable(path, "map_index out of range")
                }
                val map = maps[frame.mapIndex.toInt()]
                val offset = map.offset + (frame.pc - map.start)
                val module = modules.firstOrNull { it.id == map.moduleId }
                if (module != null) {
                    ResolvedFrame(
                        frame.pc, true, module.id, module.kind, module.packageName,
                        module.versionCode, module.fingerprint, offset,
                    )
                } else {
                    ResolvedFrame(frame.pc, false, 0L, 0, "", 0L, 0L, offset)
                }
            }
        }

        val header = XpcrHeader(
            version = version,
            abi = abi,
            ptrWidth = ptrWidth,
            flags = flags,
            pid = pid,
            uid = uid,
            tid = tid,
            sdkInt = sdkInt,
            timeMillis = timeMillis,
            signal = signal,
            sigCode = sigCode,
            faultAddr = faultAddr,
            process = stringOf(processBytes),
            threadName = stringOf(threadNameBytes),
            framesLen = framesLen,
            mapsLen = mapsLen,
            modulesLen = modulesLen,
            crumbsLen = crumbsLen,
            recordSize = recordSizeLong,
        )
        return CrashReport.Parsed(
            path = path,
            timeMillis = timeMillis,
            header = header,
            frames = frames,
            maps = maps,
            modules = modules,
            crumbs = crumbs,
            resolvedFrames = resolved,
            truncated = truncated,
            recordSize = recordSize,
        )
    }

    private fun u8(buffer: ByteBuffer): Int = buffer.get().toInt() and 0xFF

    private fun u16(buffer: ByteBuffer): Int = buffer.short.toInt() and 0xFFFF

    private fun u32(buffer: ByteBuffer): Long = buffer.int.toLong() and 0xFFFFFFFFL

    private fun u32At(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24))

    private fun stringOf(bytes: ByteArray): String {
        var end = 0
        while (end < bytes.size && bytes[end] != 0.toByte()) end++
        return String(bytes, 0, end, Charsets.UTF_8)
    }
}
