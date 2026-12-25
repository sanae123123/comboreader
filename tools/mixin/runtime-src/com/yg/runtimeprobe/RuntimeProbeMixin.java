package com.yg.runtimeprobe;

import com.yg.mixin.Inject;
import com.yg.mixin.Mixin;

/**
 * 运行时 mixin：这个类不会在构建期被织入，而是由宿主在启动时（AppComponentFactory 之后、
 * 最终 classloader 创建之前）读取 mixin.dex，在设备上把它的成员合并进目标类、再把 @Inject
 * 的回调调用插到目标方法开头。
 *
 * 目标类 BaseHostApplication 只是演示对象；实际可以用同样的方式改任何宿主/框架类。
 */
@Mixin(target = "com.combo.core.runtime.app.BaseHostApplication")
public final class RuntimeProbeMixin {

    /** 演示“加成员”：这个字段会被合并进 BaseHostApplication。 */
    public static int runtimeMarkerField;

    /** 演示“加成员”：这个方法会被合并进 BaseHostApplication。 */
    public static String runtimeMarkerMethod() {
        return "member-added-at-runtime";
    }

    @Inject(method = "onCreate", desc = "()V")
    public static void runtimeHead() {
        String marker;
        boolean field;
        try {
            Class<?> c = Class.forName("com.combo.core.runtime.app.BaseHostApplication");
            java.lang.reflect.Method m = c.getDeclaredMethod("runtimeMarkerMethod");
            marker = String.valueOf(m.invoke(null));
            field = c.getDeclaredField("runtimeMarkerField") != null;
        } catch (Throwable t) {
            marker = "ERR " + t;
            field = false;
        }
        System.out.println("[RUNTIME MIXIN] onCreate 头部注入生效；加成员: method=" + marker + " field=" + field);
    }
}
