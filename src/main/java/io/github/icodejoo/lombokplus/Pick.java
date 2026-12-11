package io.github.icodejoo.lombokplus;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 从来源类型只保留指定字段，并生成访问器、构造器和静态工厂。 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
@Repeatable(Picks.class)
public @interface Pick {
    /** 字段声明所在的源码类型。 */
    Class<?> from();

    /** 按目标成员顺序列出要保留的实例字段，可用 {@code 原名:新名} 指定生成名称。 */
    String[] fields();
}
