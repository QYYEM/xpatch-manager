package io.xpatch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class XpcrParserTest {

    @Test
    fun parsesValidRecordAndResolvesPc() {
        val bytes = buildRecord(
            frames = listOf(FrameSpec(pc = 0x7000_0100L, mapIndex = 0)),
            maps = listOf(MapSpec(start = 0x7000_0000L, end = 0x7001_0000L, offset = 0x1000L, moduleId = 1)),
            modules = listOf(ModuleSpec(id = 1, kind = 1, packageName = "libhook_core.so")),
        )
        val report = parsed(bytes, "/crash/a.xpcr")
        assertEquals(1L, report.header.version.toLong())
        assertEquals("test.process", report.header.process)
        assertEquals("main", report.header.threadName)
        assertEquals(1, report.frames.size)
        assertEquals(1, report.maps.size)
        assertEquals(1, report.modules.size)
        assertEquals(0, report.crumbs.size)
        assertEquals(bytes.size, report.recordSize)
        assertEquals(false, report.truncated)
        assertEquals(1, report.resolvedFrames.size)
        val resolved = report.resolvedFrames[0]
        assertEquals(true, resolved.mapped)
        assertEquals(1L, resolved.moduleId)
        assertEquals(1, resolved.kind)
        assertEquals("libhook_core.so", resolved.packageName)
        assertEquals(0x1100L, resolved.offset)
        assertEquals(report.header.timeMillis, report.timeMillis)
    }

    @Test
    fun unmappedFrameKeepsPcAsOffset() {
        val bytes = buildRecord(frames = listOf(FrameSpec(pc = 0x1234L, mapIndex = 0xFFFFL)))
        val report = parsed(bytes, "/crash/b.xpcr")
        val resolved = report.resolvedFrames[0]
        assertEquals(false, resolved.mapped)
        assertEquals(0x1234L, resolved.offset)
    }

    @Test
    fun frameWithUnknownModuleIsUnmappedButRecordStillParses() {
        val bytes = buildRecord(
            frames = listOf(FrameSpec(pc = 0x9000L, mapIndex = 0)),
            maps = listOf(MapSpec(start = 0x8000L, end = 0xA000L, offset = 0L, moduleId = 7)),
        )
        val report = parsed(bytes, "/crash/c.xpcr")
        assertEquals(false, report.resolvedFrames[0].mapped)
        assertEquals(0x1000L, report.resolvedFrames[0].offset)
    }

    @Test
    fun badMagicReturnsUnreadable() {
        val bytes = buildRecord().copyOf()
        bytes[0] = 'Y'.code.toByte()
        assertUnreadable(bytes)
    }

    @Test
    fun futureVersionReturnsUnreadable() {
        assertUnreadable(buildRecord(version = 2))
    }

    @Test
    fun badCrcReturnsUnreadable() {
        val bytes = buildRecord().copyOf()
        bytes[20] = (bytes[20].toInt() xor 0xFF).toByte()
        assertUnreadable(bytes)
    }

    @Test
    fun framesCountOverflowReturnsUnreadable() {
        assertUnreadable(buildRecord(framesLenOverride = 65))
    }

    @Test
    fun mapIndexOutOfRangeReturnsUnreadable() {
        assertUnreadable(buildRecord(frames = listOf(FrameSpec(pc = 0x1000L, mapIndex = 5))))
    }

    @Test
    fun truncatedRecordReturnsUnreadable() {
        val bytes = buildRecord()
        assertUnreadable(bytes.copyOf(bytes.size - 4))
    }

    @Test
    fun allZeroRecordReturnsUnreadable() {
        assertUnreadable(ByteArray(XpcrParser.HEADER_SIZE + XpcrParser.FOOTER_SIZE))
    }

    @Test
    fun oversizedPayloadReturnsUnreadable() {
        assertUnreadable(buildRecord(recordSizeOverride = XpcrParser.MAX_RECORD + 1L))
    }

    private fun parsed(bytes: ByteArray, path: String): CrashReport.Parsed {
        val report = XpcrParser.parse(bytes, path)
        assertTrue("expected Parsed, got $report", report is CrashReport.Parsed)
        return report as CrashReport.Parsed
    }

    private fun assertUnreadable(bytes: ByteArray) {
        val report = XpcrParser.parse(bytes, "/crash/bad.xpcr")
        assertTrue("expected Unreadable, got $report", report is CrashReport.Unreadable)
        assertTrue((report as CrashReport.Unreadable).reason.isNotEmpty())
    }

    private data class FrameSpec(val pc: Long, val sp: Long = 0L, val fp: Long = 0L, val mapIndex: Long)

    private data class MapSpec(
        val start: Long,
        val end: Long,
        val offset: Long,
        val moduleId: Long,
        val buildId: ByteArray = ByteArray(20),
    )

    private data class ModuleSpec(
        val id: Long,
        val kind: Int,
        val packageName: String,
        val versionCode: Long = 1L,
        val fingerprint: Long = 2L,
    )

    private fun buildRecord(
        version: Int = 1,
        frames: List<FrameSpec> = emptyList(),
        maps: List<MapSpec> = emptyList(),
        modules: List<ModuleSpec> = emptyList(),
        crumbs: List<XpcrCrumb> = emptyList(),
        framesLenOverride: Int? = null,
        recordSizeOverride: Long? = null,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(XpcrParser.MAX_RECORD)
            .order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(byteArrayOf('X'.code.toByte(), 'P'.code.toByte(), 'C'.code.toByte(), 'R'.code.toByte()))
        buffer.putShort(version.toShort())
        buffer.put(1)
        buffer.put(8)
        buffer.putInt(0)
        buffer.putInt(100)
        buffer.putInt(0)
        buffer.putInt(101)
        buffer.putInt(35)
        buffer.putLong(1700000000123L)
        buffer.putInt(11)
        buffer.putInt(0)
        buffer.putLong(0x7000_0100L)
        putField(buffer, "test.process".toByteArray(), 64)
        putField(buffer, "main".toByteArray(), 16)
        buffer.putShort((framesLenOverride ?: frames.size).toShort())
        buffer.putShort(maps.size.toShort())
        buffer.putShort(modules.size.toShort())
        buffer.putShort(crumbs.size.toShort())
        val sizeOffset = buffer.position()
        buffer.putInt(0)
        frames.forEach { frame ->
            buffer.putLong(frame.pc)
            buffer.putLong(frame.sp)
            buffer.putLong(frame.fp)
            buffer.putInt(frame.mapIndex.toInt())
        }
        maps.forEach { map ->
            buffer.putLong(map.start)
            buffer.putLong(map.end)
            buffer.putLong(map.offset)
            buffer.putInt(map.moduleId.toInt())
            buffer.put(map.buildId.copyOf(20))
        }
        modules.forEach { module ->
            buffer.putInt(module.id.toInt())
            buffer.put(module.kind.toByte())
            putField(buffer, module.packageName.toByteArray(), 64)
            buffer.putLong(module.versionCode)
            buffer.putLong(module.fingerprint)
        }
        crumbs.forEach { crumb ->
            buffer.putLong(crumb.timeMillis)
            buffer.put(crumb.kind.toByte())
            buffer.putShort(crumb.code.toShort())
            buffer.putLong(crumb.payload)
        }
        val crcAt = buffer.position()
        val recordSize = recordSizeOverride ?: crcAt.toLong() + XpcrParser.FOOTER_SIZE.toLong()
        buffer.putInt(sizeOffset, recordSize.toInt())
        val crc = CRC32()
        crc.update(buffer.array(), 0, crcAt)
        buffer.putInt(crc.value.toInt())
        buffer.put(0)
        buffer.put(byteArrayOf(0, 0, 0))
        return buffer.array().copyOf(minOf(recordSize.toInt(), buffer.capacity()).coerceAtLeast(0))
    }

    private fun putField(buffer: ByteBuffer, value: ByteArray, length: Int) {
        buffer.put(value.copyOf(length))
    }
}