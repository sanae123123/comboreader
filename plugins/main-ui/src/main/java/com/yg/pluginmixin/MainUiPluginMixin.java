package com.yg.pluginmixin;

import com.yg.mixin.Inject;
import com.yg.mixin.Mixin;

/**
 * main-ui 插件自带的运行时 mixin，直接编进插件自己的 classes.dex。
 *
 * 插件 onLoad 时通过 PatchHost.ensure 注册；宿主从插件 APK 的 classes*.dex 里提取
 * 带 @Mixin 的类写成独立补丁 dex，下一次启动时由应用启动阶段的 RuntimeMixinEngine 应用。
 */
@Mixin(target = "com.combo.core.runtime.app.BaseHostApplication")
public final class MainUiPluginMixin {

    @Inject(method = "onCreate", desc = "()V")
    public static void pluginHead() {
        System.out.println("[PLUGIN MIXIN] main-ui 通过插件注册的 mixin 已生效");
    }
}
