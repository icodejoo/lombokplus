package io.github.icodejoo.lombokplus.gradle;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/** 配置消费工程的 Lombok 默认版本、编辑器代理、OpenIDEA 设置和智能体指引。 */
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
     * @return 写入开关，未设置时任务默认开启，Gradle 属性 lombokplus.openidea 优先
     */
    public abstract Property<Boolean> getWriteOpenIdeaSettings();

    /**
     * 返回是否生成根项目智能体指引的属性。
     * @return 默认开启的开关，Gradle 属性 lombokplus.agents 优先
     */
    public abstract Property<Boolean> getGenerateAgentsGuide();

    /**
     * 返回生成指引时使用的语言属性。
     * @return zh 或 en，默认为 zh，Gradle 属性 lombokplus.agents.language 优先
     */
    public abstract Property<String> getAgentsGuideLanguage();
}
