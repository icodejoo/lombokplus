package io.github.icodejoo.lombokplus;

/** 作为纯 class 文件打包到测试库中的投影来源。 */
public final class BinarySource {
    /** 保留并重命名的实例字段。 */
    public final long id = 1L;
    /** 由 Omit 排除的实例字段。 */
    public final int secret = 2;
    /** 无需显式排除的静态字段。 */
    public static final int ignored = 3;

    /** 创建测试库的来源实例。 */
    public BinarySource() {}
}
