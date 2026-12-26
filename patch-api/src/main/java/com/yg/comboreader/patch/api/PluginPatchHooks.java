package com.yg.comboreader.patch.api;

import android.util.Log;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 宿主的插件加载钩子。
 *
 * 框架管理器上的 mixin（补丁管理插件自带）会在
 * PluginLifecycleManager.instantiatePlugin(LoadedPluginInfo) 开头调用
 * beforePluginInstantiate，把「即将实例化但还没加载入口类」的插件信息和它的
 * ClassLoader 广播出去。补丁管理插件监听这个回调，在这里为目标插件换上带
 * 插件间 mixin 补丁的类加载器。
 *
 * 这个类在宿主 APK 里，插件通过 compileOnly 引用，不要在插件 APK 里重复打包。
 */
public final class PluginPatchHooks {

    private static final String TAG = "PluginPatchHooks";

    private PluginPatchHooks() {
    }

    public interface Listener {
        /**
         * 插件实例化前调用。此时插件 ClassLoader 已经创建，但入口类还没有被加载。
         *
         * @param pluginId 插件 id
         * @param apkPath  插件 APK 路径
         * @param classLoader 即将用来加载入口类的插件 ClassLoader
         */
        void beforePluginInstantiate(String pluginId, String apkPath, ClassLoader classLoader);
    }

    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    public static void addListener(Listener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public static void removeListener(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    /** 由宿主框架管理器上的 mixin 调用。 */
    public static void beforePluginInstantiate(String pluginId, String apkPath, ClassLoader classLoader) {
        for (Listener listener : listeners) {
            try {
                listener.beforePluginInstantiate(pluginId, apkPath, classLoader);
            } catch (Throwable t) {
                Log.w(TAG, "插件加载钩子回调失败: " + pluginId, t);
            }
        }
    }
}
