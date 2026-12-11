import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.icodejoo.lombokplus"
version = "0.1.1"

/** IntelliJ IDEA 捆绑的 Java 插件标识。 */
val javaPluginId = "com.intellij.java"
/** 未提供本机安装目录时下载的固定平台版本。 */
val ideaPlatformVersion = "2026.1.1"
/** 本机平台路径优先使用 Gradle 属性，空白值视为未设置。 */
val ideaPlatformPath = providers.gradleProperty("ideaPlatformPath")
    .filter { it.isNotBlank() }
    .orElse(providers.environmentVariable("IDEA_HOME").filter { it.isNotBlank() })

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        val localPath = ideaPlatformPath.orNull
        if (localPath == null) {
            intellijIdea(ideaPlatformVersion)
        } else {
            local(localPath)
        }
        bundledPlugin(javaPluginId)
        // 自带 Lombok 的插件 ID 拼写与显示名称不同。
        testBundledPlugin("Lombook Plugin")
        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.Plugin.Java)
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.projectlombok:lombok:1.18.48")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

tasks.compileJava {
    // 仅复用纯 Java 规则，插件的构建不调用根项目 Gradle 或编译器适配层。
    source("../src/main/java/io/github/icodejoo/lombokplus/Projection.java")
}

tasks.processResources {
    from("../LICENSE") { into("META-INF") }
}

intellijPlatform {
    sandboxContainer.set(layout.buildDirectory.dir("idea-sandbox"))
    pluginConfiguration {
        ideaVersion {
            sinceBuild.set("261")
            untilBuild.set("261.*")
        }
    }
}

tasks.test {
    val temp = layout.buildDirectory.dir("idea-test-tmp")
    doFirst { temp.get().asFile.mkdirs() }
    systemProperty("java.io.tmpdir", temp.get().asFile.absolutePath)
}
