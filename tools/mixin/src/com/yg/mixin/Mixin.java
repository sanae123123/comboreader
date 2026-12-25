package com.yg.mixin;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记一个类为「补丁类」：target 是要被改写的类（二进制名，点分隔）。
 * 补丁类本身不会进入运行时，除非它的方法被注入/替换进了目标类。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Mixin {
    String target();
}
