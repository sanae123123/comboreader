package com.yg.comboreader.capability.api

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log

/**
 * 从插件 APK 的 AndroidManifest 读取能力声明。
 *
 * 框架的 PluginInfo 只保留 id/name/version/entryClass 等固定字段，自定义 meta-data 不
 * 会传出来，所以这里直接用 PackageManager 读 APK 归档（和框架安装器同一套方式）。
 */
object PluginCapabilityReader {

    private const val TAG = "PluginCapability"

    const val META_PROVIDES = "plugin.provides"
    const val META_REQUIRES = "plugin.requires"
    const val META_OPTIONAL_REQUIRES = "plugin.optionalRequires"
    const val META_LOAD_PRIORITY = "plugin.loadPriority"

    fun read(context: Context, pluginId: String, apkPath: String): PluginCapabilityDeclaration {
        val metaData = runCatching { readMetaData(context, apkPath) }
            .onFailure { Log.w(TAG, "读取插件 meta-data 失败: $pluginId ($apkPath)", it) }
            .getOrNull()
            ?: return PluginCapabilityDeclaration(pluginId)

        return PluginCapabilityDeclaration(
            pluginId = pluginId,
            provides = parseList(metaData.getString(META_PROVIDES)),
            requires = parseList(metaData.getString(META_REQUIRES)),
            optionalRequires = parseList(metaData.getString(META_OPTIONAL_REQUIRES)),
            loadPriority = parsePriority(metaData.get(META_LOAD_PRIORITY)),
        )
    }

    private fun readMetaData(context: Context, apkPath: String): android.os.Bundle? {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkPath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_META_DATA)
        }
        return info?.applicationInfo?.metaData
    }

    private fun parseList(raw: String?): List<String> =
        raw.orEmpty()
            .split(Regex("[,;\\s]+"))
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()

    private fun parsePriority(value: Any?): Int = when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull() ?: 0
        else -> 0
    }
}
