package com.yg.patchdemo;

import com.yg.mixin.Inject;
import com.yg.mixin.Mixin;

/**
 * 演示补丁：在不改 combolite-core 源码的前提下，给 BaseHostApplication.onCreate 插一行日志。
 * 目标类来自 combolite-core 的 AAR（classes.jar），由 weaver 在构建期织入。
 */
@Mixin(target = "com.combo.core.runtime.app.BaseHostApplication")
public final class CoreStartupProbeMixin {

    @Inject(method = "onCreate", desc = "()V")
    public static void onCreateHead() {
        System.out.println("[MIXIN] BaseHostApplication.onCreate 已被补丁织入");
    }
}
