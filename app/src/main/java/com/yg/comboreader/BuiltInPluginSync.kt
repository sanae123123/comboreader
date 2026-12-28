package com.yg.comboreader

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.combo.core.runtime.PluginManager
import com.combo.core.runtime.installer.InstallerManager
import com.yg.comboreader.update.api.PluginUpdateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * 把 assets 里的内置插件同步到已安装列表。
 *
 * 只有这两种情况才覆盖安装：
 * 1. 这个插件还没装；
 * 2. 已安装 APK 和 assets 里的 APK 字节不同（SHA-256 比较）。
 *
 * 例外是插件级更新：已经单独从 Release 装过、且宿主版本还没变的插件会跳过覆盖，
 * 免得旧宿主里的内置 APK 把刚更新的插件盖回去。宿主升级后恢复正常同步。
 *
 * 内容相同直接跳过，插件当前的启用 / 停用状态原样保留。冷启动后面照常由
 * PluginCapabilityManager 把已启用的插件加载进内存 —— 加载和安装是两回事。
 */
internal object BuiltInPluginSync {

    private const val TAG = "PluginAssets"
    const val BUILTIN_ASSETS_DIR = "debug_plugins"

    data class Report(
        val installed: List<String>,
        val skipped: List<String>,
        val failed: List<String>,
    )

    suspend fun sync(
        context: Context,
        assetsDir: String = BUILTIN_ASSETS_DIR,
    ): Report = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val assetNames = try {
            app.assets.list(assetsDir).orEmpty().filter { it.endsWith(".apk", ignoreCase = true) }
        } catch (t: Throwable) {
            Timber.tag(TAG).w(t, "读取 assets/$assetsDir 失败")
            return@withContext Report(emptyList(), emptyList(), emptyList())
        }
        if (assetNames.isEmpty()) return@withContext Report(emptyList(), emptyList(), emptyList())

        val installed = try {
            PluginManager.getAllInstallPlugins().associateBy { it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // 读不到已安装列表时宁可这次不装，也别把本来没变的插件全量覆盖一遍。
            Timber.tag(TAG).e(t, "读取已安装插件失败，跳过这次内置插件同步")
            return@withContext Report(emptyList(), emptyList(), assetNames)
        }

        val installedNames = ArrayList<String>()
        val skippedNames = ArrayList<String>()
        val failedNames = ArrayList<String>()
        val tmpDir = File(app.cacheDir, "builtin-plugin-sync").apply { mkdirs() }
        val overrides = PluginUpdateStore.overrides(app)
        val hostVersion = BuildConfig.VERSION_NAME

        for (name in assetNames) {
            val tmp = File(tmpDir, name)
            try {
                app.assets.open("$assetsDir/$name").use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                val pluginId = packageInfo(app, tmp)?.packageName
                if (pluginId == null) {
                    Timber.tag(TAG).w("$name 读不出包名，跳过")
                    skippedNames.add(name)
                    continue
                }

                val oldFile = installed[pluginId]?.path?.let(::File)
                if (oldFile != null && oldFile.exists() && sha256(tmp) == sha256(oldFile)) {
                    if (overrides.containsKey(pluginId)) {
                        PluginUpdateStore.clear(app, pluginId)
                    }
                    skippedNames.add(pluginId)
                    continue
                }

                val override = overrides[pluginId]
                if (override != null && override.hostVersion == hostVersion) {
                    skippedNames.add(pluginId)
                    Timber.tag(TAG).i(
                        "保留单独更新的插件：$pluginId（${override.versionName}#${override.versionCode}，宿主 $hostVersion 未变）"
                    )
                    continue
                }

                val reason = if (oldFile?.exists() == true) "内容有变化" else "未安装"
                when (val result = PluginManager.installerManager.installPlugin(tmp, forceOverwrite = true)) {
                    is InstallerManager.InstallResult.Success -> {
                        installedNames.add(pluginId)
                        if (override != null) {
                            // 宿主已经升级，这一版内置 APK 接管；记录清掉。
                            PluginUpdateStore.clear(app, pluginId)
                        }
                        Timber.tag(TAG).i("内置插件同步: $pluginId（$reason）")
                    }

                    is InstallerManager.InstallResult.Failure -> {
                        failedNames.add(pluginId)
                        Timber.tag(TAG).e("内置插件安装失败: $pluginId -> ${result.reason}", result.exception)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                failedNames.add(name)
                Timber.tag(TAG).e(t, "处理内置插件 $name 失败")
            } finally {
                tmp.delete()
            }
        }

        Report(
            installed = installedNames,
            skipped = skippedNames,
            failed = failedNames,
        )
    }

    private fun packageInfo(context: Context, apk: File) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(
                apk.absolutePath,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        }

    private fun sha256(file: File): String = file.inputStream().use(::sha256)

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
    }
}
