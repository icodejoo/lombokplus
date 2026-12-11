package io.github.icodejoo.lombokplus.gradle;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/** 配置消费工程的 Lombok 默认版本、编辑器代理和 OpenIDEA 设置。 */
public abstract class LombokPlusExtension {
    /** 创建 Gradle 管理的扩展。 */
    public LombokPlusExtension() {}

    /**
     * 返回未声明 Lombok 时使用的版本属性。
     * @return Lombok 的默认依赖版本，初始值为 1.18.48
     */
    public abstract Property<String> getLombokVersion();

    /**
     * 返回编辑器代理的输出路径属性。
     * @return 合并代理的位置，默认取 Gradle 属性 lombokplus.agentFile 或用户主目录下的固定路径
     */
    public abstract RegularFileProperty getAgentFile();

    /**
     * 返回是否自动维护 OpenIDEA 项目设置的属性。
     * @return 默认关闭的开关，Gradle 属性 lombokplus.openidea 优先
     */
    public abstract Property<Boolean> getWriteOpenIdeaSettings();
}
