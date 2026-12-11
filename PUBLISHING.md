---
title: lombokplus 发布到 Maven Central
status: active
updated: 2026-12-11
summary: 记录独立仓库发布前提、本地干跑、Central Portal 上传和 Gradle 插件发布
---
# lombokplus 发布到 Maven Central

## TL;DR

当前版本是 `0.1.1`（预发布），通过 GitHub Releases 和 JitPack 提供，尚未发布到 Maven Central。发布到 Maven Central 前，确认坐标归属，填写 POM 并准备签名，最后由维护者在 Central Portal 提交正式版本。

## 发布前由维护者完成

1. 本仓库是独立仓库，自带 Gradle wrapper，依赖版本在 `build.gradle.kts` 中显式声明，构建需要 JDK 25。发布前把仓库设为公开（Central 要求源码可访问），并确认提交历史里没有密钥、令牌或本机路径。
2. 在 Sonatype Central Portal 添加命名空间 `io.github.icodejoo`，按页面提示在 GitHub 账号 `icodejoo` 下创建指定名称的临时公开仓库，完成命名空间验证。[命名空间验证](https://central.sonatype.org/register/namespace/)
3. 在 Central Portal 生成用户令牌供 API 或 CI 使用。通过网页手动上传时，使用已登录的 Portal 会话。令牌与签名私钥、口令只从环境变量或 CI 密钥库提供。[用户令牌](https://central.sonatype.org/publish/generate-portal-token/)
4. 生成用于制品签名的 GPG 密钥对，将公钥发布到 Central 支持的公钥服务器。构建时通过 `SIGNING_KEY` 注入 ASCII-armored 私钥，若有口令则通过 `SIGNING_PASSWORD` 注入。签名构建使用 `--no-configuration-cache`，避免将签名配置持久化到 Gradle 配置缓存。[Central 的 GPG 指南](https://central.sonatype.org/publish/requirements/gpg/)
5. POM 的项目主页与 SCM 使用预期仓库地址 `https://github.com/icodejoo/lombokplus`。用户创建该仓库后需确认该地址，必要时在 `build.gradle.kts` 中修改。在同一文件填写开发者姓名与邮箱，清除这两项的 `TODO-` 占位值。检查 POM 的坐标、项目说明和 Apache-2.0 许可证，正式版本需移除 `-SNAPSHOT` 后缀。[Central 制品要求](https://central.sonatype.org/publish/requirements/)

## 本地干跑

在仓库根目录运行以下命令。Windows PowerShell 使用 `gradlew.bat`。

```sh
./gradlew test jar sourcesJar javadocJar
./gradlew publishToMavenLocal -Dmaven.repo.local=./build/local-maven
./gradlew verifyPublishMetadata
```

未设置 `SIGNING_KEY` 时，本地 Maven 仓库应包含主 JAR、源码 JAR、Javadoc JAR、POM 和插件标记 POM，签名会跳过。检查主制品的 POM 没有依赖段。第三条命令在占位符仍存在时应失败，并列出待填字段。试用时让消费工程的 `mavenLocal()` 指向同一个本地 Maven 仓库。

## Central Portal 上传

完成正式版本构建、元数据校验及签名后，按 Maven 仓库目录布局打包。主 JAR、`-sources.jar`、`-javadoc.jar` 和 POM 每个文件均需对应的 `.asc` 签名以及 `.md5`、`.sha1` 校验和。签名文件和校验和文件无需再相互签名或生成校验和。[Central 制品要求](https://central.sonatype.org/publish/requirements/)

ZIP 从 groupId 对应的路径开始。制品位于 `io/github/icodejoo/lombokplus/<正式版本>/`。登录 Central Portal，进入 **Publish Component**，选择 ZIP 并提交。等 Portal 完成校验，再由维护者确认发布。[Central Portal 上传指南](https://central.sonatype.org/publish/publish-portal-upload/)

## 发布 Gradle 插件

插件 `io.github.icodejoo.lombokplus` 与注解处理器共用主 JAR。插件从该 JAR 取得自身的注解和处理器，开发和 TestKit 测试也须用构建出的 JAR 加载插件。插件标记的 artifactId 为 `io.github.icodejoo.lombokplus.gradle.plugin`，它的 POM 指向主制品。本地试用时，在消费工程的 `settings.gradle.kts` 中加入 `pluginManagement { repositories { mavenLocal() } }`，让它指向同一个本地 Maven 仓库。

构建主 JAR 时一并打包中英文 `AGENTS.md` 指引模板，并把制品版本写入 manifest 的 `Implementation-Version`。手动验证生成任务时，在消费工程执行 `./gradlew generateAgentsGuide`。[使用说明](README.md#自动生成-agentsmd默认开启)

正式发布时由维护者注册 Gradle Plugin Portal 账号，完成插件 ID 归属验证并生成 API 密钥。在发布构建中应用 `id("com.gradle.plugin-publish") version "<选定版本>"`，使用现有的 `gradlePlugin` 声明与 `website`、`vcsUrl`，再运行 `./gradlew publishPlugins`。`gradle.publish.key` 和 `gradle.publish.secret` 仅写入用户级 `gradle.properties` 或由发布环境提供，环境变量使用 `GRADLE_PUBLISH_KEY` 和 `GRADLE_PUBLISH_SECRET`。凭据不得进入仓库。

在 Plugin Portal 发布前，可以在消费工程的 `settings.gradle.kts` 开头用 JitPack 直接解析主 JAR。**已在全新小工程实测**：Gradle 守护进程用 JDK 21，只写一行 `id("io.github.icodejoo.lombokplus") version "<提交号>"`，即可编译并运行 `@Pick`，`installEditorAgent` 生成的代理内容正确。

```kotlin
pluginManagement {
    repositories {
        // 只放行这一个 group，其他依赖不会从 JitPack 下载
        maven("https://jitpack.io") { content { includeGroup("com.github.icodejoo.lombokplus") } }
        gradlePluginPortal()
        mavenCentral()
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "io.github.icodejoo.lombokplus") {
                useModule("com.github.icodejoo.lombokplus:lombokplus:${requested.version}")
            }
        }
    }
}
```

注意 JitPack 的 group 规则：构建只发布一个制品时 group 是 `com.github.<用户>`，发布了多个制品（本项目从 `01724ff` 起同时发布主 JAR 和插件标记）时 group 变成 `com.github.<用户>.<仓库>`。所以 `01724ff` 及以后的提交，主 JAR 的坐标是 `com.github.icodejoo.lombokplus:lombokplus:<提交号>`；更早的提交（例如 `f769650d22`）仍是 `com.github.icodejoo:lombokplus:<提交号>`。`com.github.icodejoo:lombokplus:01724ff` 只是一个指向新 group 的聚合 POM，没有 JAR，不能直接使用。版本应固定为提交号或标签，不要用会漂移的分支名。
