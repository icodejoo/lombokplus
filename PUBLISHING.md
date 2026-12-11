---
title: lombokplus 发布到 Maven Central
status: active
updated: 2026-12-11
summary: 记录独立仓库发布前提、本地干跑和 Central Portal 上传步骤
---
# lombokplus 发布到 Maven Central

## TL;DR

当前版本是 `io.github.icodejoo:lombokplus:0.1.0-SNAPSHOT`，仅用于本地验证。正式发布前，确认坐标归属，把仓库设为公开，填写 POM 并准备签名，最后由维护者在 Central Portal 提交正式版本。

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

未设置 `SIGNING_KEY` 时，本地 Maven 仓库应包含主 JAR、源码 JAR、Javadoc JAR 和 POM，签名会跳过。检查 POM 中没有 Lombok 或 ECJ 依赖。第三条命令在占位符仍存在时应失败，并列出待填字段。试用时让消费工程的 `mavenLocal()` 指向同一个本地 Maven 仓库。

## Central Portal 上传

完成正式版本构建、元数据校验及签名后，按 Maven 仓库目录布局打包。主 JAR、`-sources.jar`、`-javadoc.jar` 和 POM 每个文件均需对应的 `.asc` 签名以及 `.md5`、`.sha1` 校验和。签名文件和校验和文件无需再相互签名或生成校验和。[Central 制品要求](https://central.sonatype.org/publish/requirements/)

ZIP 从 groupId 对应的路径开始。制品位于 `io/github/icodejoo/lombokplus/<正式版本>/`。登录 Central Portal，进入 **Publish Component**，选择 ZIP 并提交。等 Portal 完成校验，再由维护者确认发布。[Central Portal 上传指南](https://central.sonatype.org/publish/publish-portal-upload/)
