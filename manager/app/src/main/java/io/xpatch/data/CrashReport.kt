package io.xpatch.data

sealed interface CrashReport {
    val path: String
    val timeMillis: Long

    data class Parsed(
        override val path: String,
        override val timeMillis: Long,
        val header: XpcrHeader,
        val frames: List<XpcrFrame>,
        val maps: List<XpcrMap>,
        val modules: List<XpcrModule>,
        val crumbs: List<XpcrCrumb>,
        val resolvedFrames: List<ResolvedFrame>,
        val truncated: Boolean,
        val recordSize: Int,
        val autoRemoved: Boolean = false,
    ) : CrashReport

    data class Unreadable(
        override val path: String,
        val reason: String,
    ) : CrashReport {
        override val timeMillis: Long = 0L
    }

    data class OwnText(
        override val path: String,
        override val timeMillis: Long,
        val text: String,
    ) : CrashReport
}

data class XpcrHeader(
    val version: Int,
    val abi: Int,
    val ptrWidth: Int,
    val flags: Long,
    val pid: Long,
    val uid: Long,
    val tid: Long,
    val sdkInt: Long,
    val timeMillis: Long,
    val signal: Long,
    val sigCode: Long,
    val faultAddr: Long,
    val process: String,
    val threadName: String,
    val framesLen: Int,
    val mapsLen: Int,
    val modulesLen: Int,
    val crumbsLen: Int,
    val recordSize: Long,
)

data class XpcrFrame(
    val pc: Long,
    val sp: Long,
    val fp: Long,
    val mapIndex: Long,
)

data class XpcrMap(
    val start: Long,
    val end: Long,
    val offset: Long,
    val moduleId: Long,
    val buildId: ByteArray,
)

data class XpcrModule(
    val id: Long,
    val kind: Int,
    val packageName: String,
    val versionCode: Long,
    val fingerprint: Long,
)

data class XpcrCrumb(
    val timeMillis: Long,
    val kind: Int,
    val code: Int,
    val payload: Long,
)

data class ResolvedFrame(
    val pc: Long,
    val mapped: Boolean,
    val moduleId: Long,
    val kind: Int,
    val packageName: String,
    val versionCode: Long,
    val fingerprint: Long,
    val offset: Long,
)
