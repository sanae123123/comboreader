package com.yg.comboreader.patch.api

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * 补丁运行选项，存于 `files/patch-settings.json`。
 *
 * 宿主启动阶段要用它，所以这里只读文件、不依赖 Context；补丁管理面板通过
 * Context 读写同一份文件。
 */
object PatchSettings {

    private const val TAG = "PatchSettings"
    private const val FILE_NAME = "patch-settings.json"
    private const val KEY_ALLOW_HOST_MISMATCH = "allowHostMismatch"

    /**
     * 宿主版本变化后，是否仍尝试应用已登记的插件 mixin。
     *
     * 默认开启：像 Fabric Mixin 一样逐个目标/注入点尝试，找不到的单独跳过；
     * 关闭后恢复为 HOST_ID 严格匹配，版本不同就整批跳过。
     */
    fun allowHostMismatch(filesDir: File): Boolean {
        val file = File(filesDir, FILE_NAME)
        if (!file.isFile) {
            return true
        }
        return try {
            JSONObject(file.readText()).optBoolean(KEY_ALLOW_HOST_MISMATCH, true)
        } catch (t: Throwable) {
            Log.w(TAG, "读补丁设置失败，按默认开启处理", t)
            true
        }
    }

    fun allowHostMismatch(context: Context): Boolean = allowHostMismatch(context.filesDir)

    fun setAllowHostMismatch(context: Context, enabled: Boolean) {
        setAllowHostMismatch(context.filesDir, enabled)
    }

    fun setAllowHostMismatch(filesDir: File, enabled: Boolean) {
        try {
            filesDir.mkdirs()
            val file = File(filesDir, FILE_NAME)
            val root = if (file.isFile) {
                try {
                    JSONObject(file.readText())
                } catch (t: Throwable) {
                    JSONObject()
                }
            } else {
                JSONObject()
            }
            root.put(KEY_ALLOW_HOST_MISMATCH, enabled)
            val tmp = File(filesDir, "$FILE_NAME.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "写补丁设置失败", t)
        }
    }
}
