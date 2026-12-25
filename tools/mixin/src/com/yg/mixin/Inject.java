package com.yg.mixin;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 把当前静态方法（必须是 ()V）调用插到目标方法的开头。
 * method/desc 是目标方法在字节码里的名字和描述符。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Inject {
    String method();
    String desc();
}
