package io.github.icodejoo.lombokplus;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 保留来源中未列入排除清单的实例字段，并生成访问器、构造器和静态工厂。 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
@Repeatable(Omits.class)
public @interface Omit {
    /** 字段声明所在的源码类型。 */
    Class<?> from();

    /** 按原名列出要排除的实例字段，清单外的新字段也会随来源一同投影。 */
    String[] fields();

    /** 为保留的实例字段指定生成名称，每项使用 {@code 原名:新名}，例如 {@code id:userId}。 */
    String[] alias() default {};
}
