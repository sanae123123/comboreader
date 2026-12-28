package com.yg.comboreader.plugin.update

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.combo.core.runtime.PluginManager
import com.combo.core.runtime.installer.InstallerManager
import com.yg.comboreader.update.api.PluginUpdateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal sealed interface PluginInstallOutcome {
    data class Installed(val message: String) : PluginInstallOutcome
    data class Failed(val message: String) : PluginInstallOutcome
}

internal sealed interface HostInstallOutcome {
    /** 已打开系统安装器。 */
    data class InstallerOpened(val message: String) : HostInstallOutcome

    /** 还没允许「安装未知应用」；UI 打开设置页让用户授权。 */
    data object NeedsPermission : HostInstallOutcome

    data class Failed(val message: String) : HostInstallOutcome
}

internal suspend fun installPluginUpdate(
    context: Context,
    plugin: RemotePlugin,
    releaseTag: String,
    repository: UpdateRepository,
): PluginInstallOutcome = withContext(Dispatchers.IO) {
    if (plugin.downloadUrl.isBlank() || plugin.sha256.isBlank()) {
        return@withContext PluginInstallOutcome.Failed("本次 Release 没有提供这个插件的 APK 或校验值")
    }
    val tmp = File(
        context.cacheDir,
        "update-${System.currentTimeMillis()}-${safeApkName(plugin.apkName, "plugin.apk")}",
    )
    try {
        repository.download(plugin.downloadUrl, tmp, plugin.sha256)
        val archive = archiveInfo(context, tmp)
            ?: return@withContext PluginInstallOutcome.Failed("下载的插件 APK 无法解析")
        if (archive.packageName != plugin.id) {
            return@withContext PluginInstallOutcome.Failed(
                "下载的 APK 包名不对：${archive.packageName}，期望 ${plugin.id}"
            )
        }
        if (longVersionCode(archive) != plugin.versionCode) {
            return@withContext PluginInstallOutcome.Failed(
                "下载的插件版本与发布清单不一致（${longVersionCode(archive)} != ${plugin.versionCode}）"
            )
        }

        when (val result = PluginManager.installerManager.installPlugin(tmp, forceOverwrite = true)) {
            is InstallerManager.InstallResult.Success -> {
                val info = result.pluginInfo
                val installedSha = runCatching {
                    File(info.path).takeIf { it.isFile }?.let(PluginUpdateStore::sha256)
                }.getOrNull().orEmpty().ifBlank { plugin.sha256 }
                // 记下「这个插件是在当前宿主版本上独立更新的」；下次启动时内置插件同步会保留它。
                PluginUpdateStore.markInstalled(
                    context = context,
                    pluginId = info.id,
                    versionCode = info.versionCode,
                    versionName = info.versionName,
                    sha256 = installedSha,
                    release = releaseTag,
                )
                PluginInstallOutcome.Installed(
                    "已安装 ${info.name} ${info.versionName}，重启应用后生效"
                )
            }

            is InstallerManager.InstallResult.Failure ->
                PluginInstallOutcome.Failed("安装失败：${result.reason}")
        }
    } catch (t: Throwable) {
        PluginInstallOutcome.Failed(t.message ?: "下载或安装失败")
    } finally {
        tmp.delete()
    }
}

/**
 * 下载宿主 APK、校验包名和版本，然后拉起系统安装器。
 * 下载缓存放在 files/updates；FileProvider 在宿主清单里声明。
 */
internal suspend fun installHostUpdate(
    context: Context,
    host: RemoteHost,
    repository: UpdateRepository,
): HostInstallOutcome {
    if (host.downloadUrl.isBlank() || host.sha256.isBlank()) {
        return HostInstallOutcome.Failed("本次 Release 没有提供宿主 APK 或校验值")
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        !context.packageManager.canRequestPackageInstalls()
    ) {
        return HostInstallOutcome.NeedsPermission
    }

    val apk = try {
        withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { old ->
                if (old.isFile && old.name != safeApkName(host.apkName, "ComboReader-update.apk")) {
                    old.delete()
                }
            }
            val target = File(dir, safeApkName(host.apkName, "ComboReader-update.apk"))
            val cached = target.isFile && runCatching {
                PluginUpdateStore.sha256(target).equals(host.sha256, ignoreCase = true)
            }.getOrDefault(false)
            if (!cached) {
                repository.download(host.downloadUrl, target, host.sha256)
            }
            target
        }
    } catch (t: Throwable) {
        return HostInstallOutcome.Failed(t.message ?: "下载宿主 APK 失败")
    }

    val archive = archiveInfo(context, apk)
        ?: return HostInstallOutcome.Failed("下载的宿主 APK 无法解析")
    if (archive.packageName != context.packageName) {
        apk.delete()
        return HostInstallOutcome.Failed("下载的 APK 不是 ComboReader 宿主")
    }
    if (host.versionCode > 0L && longVersionCode(archive) != host.versionCode) {
        apk.delete()
        return HostInstallOutcome.Failed(
            "下载的宿主版本与发布清单不一致（${longVersionCode(archive)} != ${host.versionCode}）"
        )
    }

    return openHostInstaller(context, apk)
}

internal fun openUnknownSourcesSettings(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun openHostInstaller(context: Context, apk: File): HostInstallOutcome {
    val uri = try {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
    } catch (t: Throwable) {
        return HostInstallOutcome.Failed("宿主没有配置更新文件提供者：${t.message ?: t.javaClass.simpleName}")
    }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    intent.clipData = ClipData.newRawUri("apk", uri)
    return try {
        context.startActivity(intent)
        HostInstallOutcome.InstallerOpened("已打开系统安装器，按提示安装宿主新版本")
    } catch (e: ActivityNotFoundException) {
        HostInstallOutcome.Failed("没有找到系统安装器")
    } catch (t: Throwable) {
        HostInstallOutcome.Failed("打开系统安装器失败：${t.message ?: t.javaClass.simpleName}")
    }
}

internal fun canInstallUnknownApps(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

internal fun hostVersionCode(context: Context): Long {
    val info = packageInfo(context) ?: return 0L
    return longVersionCode(info)
}

internal fun hostVersionName(context: Context): String =
    packageInfo(context)?.versionName.orEmpty()

private fun packageInfo(context: Context): PackageInfo? = runCatching {
    val pm = context.packageManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, 0)
    }
}.getOrNull()

private fun archiveInfo(context: Context, apk: File): PackageInfo? = runCatching {
    val pm = context.packageManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageArchiveInfo(apk.absolutePath, 0)
    }
}.getOrNull()

private fun longVersionCode(info: PackageInfo): Long =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else {
        @Suppress("DEPRECATION")
        info.versionCode.toLong()
    }

private fun safeApkName(name: String, fallback: String): String {
    val base = File(name).name
    return if (base.isNotBlank() && base.endsWith(".apk", ignoreCase = true)) base else fallback
}
