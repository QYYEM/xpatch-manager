package io.xpatch.patch

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

object InstallHelper {

    fun canInstall(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        val intent = Intent(
            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            android.net.Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun signatureMatches(context: Context, packageName: String, certDer: ByteArray? = null): Boolean? {
        val installed = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }.getOrNull() ?: return null

        val installedSignatures = installed.signatures ?: return null
        if (installedSignatures.isEmpty()) return null

        val ours = certDer ?: return null

        val oursDigest = MessageDigest.getInstance("SHA-256").digest(ours)
        return installedSignatures.any { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .contentEquals(oursDigest)
        }
    }

    fun installWithSystem(context: Context, apk: File): Boolean =
        installWithPreferred(context, apk, null) != InstallLaunch.NO_INSTALLER

    /**
     * 按设置里选定的安装器安装；[preferredPackage] 为空时等同于系统默认（弹出选择器）。
     * 指定的安装器不可用（被卸载/被禁用）时自动回退系统选择器。
     */
    fun installWithPreferred(
        context: Context,
        apk: File,
        preferredPackage: String?,
    ): InstallLaunch {
        if (preferredPackage.isNullOrBlank()) {
            return if (openWith(context, apk)) InstallLaunch.LAUNCHED else InstallLaunch.NO_INSTALLER
        }
        val launched = runCatching {
            val uri = FileProvider.getUriForFile(context, "io.xpatch.files", apk)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .setPackage(preferredPackage)
                .addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK,
                )
            context.startActivity(intent)
        }.isSuccess
        if (launched) {
            return InstallLaunch.LAUNCHED
        }
        return if (openWith(context, apk)) InstallLaunch.LAUNCHED_FALLBACK else InstallLaunch.NO_INSTALLER
    }

    /** 列出当前能接收 APK 安装请求的应用（按包名去重，系统安装器优先）。 */
    fun listInstallers(context: Context): List<InstallerOption> {
        val probe = Intent(Intent.ACTION_VIEW)
            .setDataAndType(android.net.Uri.parse("file:///dummy.apk"), APK_MIME)
        val activities = runCatching {
            context.packageManager.queryIntentActivities(probe, 0)
        }.getOrDefault(emptyList())

        val result = LinkedHashMap<String, InstallerOption>()
        activities.forEach { resolved ->
            val info = resolved.activityInfo ?: return@forEach
            val pkg = info.packageName ?: return@forEach
            if (pkg == context.packageName) return@forEach
            val system = isSystemInstaller(pkg, info.name)
            val label = runCatching { resolved.loadLabel(context.packageManager).toString() }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: pkg
            val previous = result[pkg]
            if (previous == null || (!previous.isSystemInstaller && system)) {
                result[pkg] = InstallerOption(pkg, label, system)
            }
        }
        return result.values.sortedWith(
            compareByDescending<InstallerOption> { it.isSystemInstaller }
                .thenBy { it.label.lowercase() },
        )
    }

    /** 包名对应的应用名；已卸载或读取失败时回退包名。 */
    fun installerLabel(context: Context, packageName: String): String {
        if (packageName.isBlank()) return "系统默认"
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
    }

    private fun isSystemInstaller(packageName: String, activityName: String?): Boolean {
        val activity = activityName.orEmpty()
        return packageName.contains("packageinstaller", true) ||
            activity.contains("PackageInstaller", true) ||
            packageName == "com.android.packageinstaller" ||
            packageName == "com.google.android.packageinstaller"
    }


    fun openWith(context: Context, apk: File): Boolean {
        val uri = FileProvider.getUriForFile(context, "io.xpatch.files", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK,
            )
        return runCatching {
            context.startActivity(
                Intent.createChooser(intent, "选择打开方式")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
    }

    fun shareApk(context: Context, apk: File): Boolean {
        val uri = FileProvider.getUriForFile(context, "io.xpatch.files", apk)
        val intent = Intent(Intent.ACTION_SEND)
            .setType(APK_MIME)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK,
            )
        return runCatching {
            context.startActivity(
                Intent.createChooser(intent, "分享安装包")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
    }

    fun uninstallIntent(packageName: String): Intent =
        Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:$packageName"))
            .putExtra(Intent.EXTRA_RETURN_RESULT, true)

    fun openDocument(context: Context, uri: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(android.net.Uri.parse(uri), APK_MIME)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK,
            )
        return runCatching {
            context.startActivity(
                Intent.createChooser(intent, "打开方式").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
    }

    fun hasInstaller(context: Context): Boolean {
        val probe = Intent(Intent.ACTION_VIEW)
            .setDataAndType(android.net.Uri.parse("file:///dummy.apk"), APK_MIME)
        return resolveInstaller(context, probe) != null
    }

    private fun resolveInstaller(context: Context, intent: Intent): ComponentName? {
        val candidates = context.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        val match = candidates.firstOrNull { activity ->
            activity.activityInfo.packageName.contains("packageinstaller", true) ||
                activity.activityInfo.name.contains("PackageInstaller", true) ||
                activity.activityInfo.packageName.contains("installer", true)
        } ?: candidates.firstOrNull()
        val info = match?.activityInfo ?: return null
        return ComponentName(info.packageName, info.name)
    }

    private const val APK_MIME = "application/vnd.android.package-archive"
}

/** 一个能接收 APK 安装请求的应用。 */
data class InstallerOption(
    val packageName: String,
    val label: String,
    val isSystemInstaller: Boolean,
)

/** installWithPreferred 的启动结果。 */
enum class InstallLaunch {
    /** 已按设置的安装器调起。 */
    LAUNCHED,

    /** 设置的安装器不可用，已回退系统选择器。 */
    LAUNCHED_FALLBACK,

    /** 没有任何可用安装器。 */
    NO_INSTALLER,
}
