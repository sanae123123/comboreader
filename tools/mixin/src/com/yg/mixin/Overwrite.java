package com.yg.mixin;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 用当前方法的方法体替换目标方法的方法体。
 * method/desc 是目标方法在字节码里的名字和描述符。
 * 注意：现阶段只支持方法体不引用本补丁类自身成员（字段/方法）的写法。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Overwrite {
    String method();
    String desc();
}
