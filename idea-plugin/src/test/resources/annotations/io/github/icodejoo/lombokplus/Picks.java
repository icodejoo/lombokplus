package io.github.icodejoo.lombokplus;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 多个 {@link Pick} 声明的容器。 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface Picks {
    /** 按书写顺序列出字段选择。 */
    Pick[] value();
}
