import com.sun.nio.file.ExtendedOpenOption
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.HexFormat
import org.gradle.api.attributes.java.TargetJvmVersion
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.external.javadoc.StandardJavadocDocletOptions
import org.gradle.plugin.devel.tasks.ValidatePlugins
import org.gradle.plugins.ide.eclipse.model.Classpath as EclipseClasspathFile
import org.gradle.plugins.ide.eclipse.model.Container
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    `java-gradle-plugin`
    eclipse
    `maven-publish`
    signing
}

group = "io.github.icodejoo"
version = "0.1.0-SNAPSHOT"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
    withSourcesJar()
    withJavadocJar()
}

/** 插件在较旧的 Gradle JVM 上运行，处理器仍由 Java 25 工具链加载。 */
val pluginJavaVersion = 17
/** 插件源码独立编译，不能引用主源码集里的处理器。 */
val pluginSources = sourceSets.create("plugin")
dependencies {
    add(pluginSources.compileOnlyConfigurationName, gradleApi())
    testImplementation(gradleTestKit())
}
tasks.named<JavaCompile>(pluginSources.compileJavaTaskName) {
    options.encoding = "UTF-8"
    options.release = pluginJavaVersion
}
tasks.named<ValidatePlugins>("validatePlugins") {
    classes.setFrom(pluginSources.output.classesDirs)
    classpath.setFrom(pluginSources.compileClasspath)
}

// 插件标记解析的是同一个 jar。发布变体声明可加载插件的 JVM 下限，处理器仍需 JDK 25。
listOf(configurations.apiElements, configurations.runtimeElements).forEach { variant ->
    variant.configure { attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, pluginJavaVersion) }
}

repositories { mavenCentral() }

// 本处理器验证过的 Lombok 版本，升级时同步 Projection、LombokVersionTest 和插件默认值。
val lombokVersion = "1.18.48"
// 测试用的 JUnit 版本，由 junit-bom 统一管理 jupiter 与 platform-launcher。
val junitVersion = "6.1.3"
val lombokBinary = configurations.create("lombokBinary") {
    isCanBeConsumed = false
}
dependencies {
    add(lombokBinary.name, "org.projectlombok:lombok:$lombokVersion")
    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 仅为编译 handler 展开 Lombok 私有 API，发布的 jar 不携带这些类。
val lombokApi = tasks.register<Sync>("unpackLombokApi") {
    from({ zipTree(lombokBinary.singleFile) })
    include("SCL.lombok/**/*.SCL.lombok")
    eachFile {
        path = path.removePrefix("SCL.lombok/").removeSuffix(".SCL.lombok") + ".class"
    }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("lombok-api"))
}

// 升级 ECJ 后需重跑编译测试和 jdtls 验证脚本。
val ecjVersion = "3.46.100"
val ecjBinary = configurations.create("ecjBinary") {
    isCanBeResolved = true
    isCanBeConsumed = false
}
dependencies {
    add(ecjBinary.name, "org.eclipse.jdt:ecj:$ecjVersion")
    compileOnly(files(ecjBinary))
    compileOnly(files(lombokBinary))
    compileOnly(files(lombokApi.map { it.destinationDir }).builtBy(lombokApi))
}

// javac 构建与 jdtls 导入使用同一份 JDK 内部包导出清单。
val javacExports = listOf("code", "model", "parser", "tree", "util").map { pkg ->
    "jdk.compiler/com.sun.tools.javac.$pkg=ALL-UNNAMED"
}

tasks.compileJava {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-proc:none")
    for (export in javacExports) {
        options.compilerArgs.addAll(listOf("--add-exports", export))
    }
}

tasks.javadoc {
    source(pluginSources.allJava)
    classpath += pluginSources.compileClasspath
    (options as StandardJavadocDocletOptions).apply {
        encoding = "UTF-8"
        docEncoding = encoding
        charSet = encoding
        // 每个内部包使用独立的 --add-exports 参数，与 javac 编译保持一致。
        addMultilineStringsOption("-add-exports").value = javacExports
    }
}

tasks.jar {
    // jdtls 验证脚本使用稳定的本地文件名，Maven 发布仍由坐标决定制品名。
    archiveFileName = "${project.name}.jar"
    from(pluginSources.output)
    // 指引从发布 JAR 读取构建时版本，避免使用消费工程的版本。
    manifest.attributes["Implementation-Version"] = project.version.toString()
}

tasks.named<Jar>("sourcesJar") { from(pluginSources.allSource) }

tasks.withType<Jar>().configureEach {
    from("LICENSE") { into("META-INF") }
}

/** 发布元数据待填写时统一使用此前缀。 */
val pomPlaceholder = "TODO-"
/** 独立公开仓库的预期地址，创建仓库后由维护者确认。 */
val projectHomepage = "https://github.com/icodejoo/lombokplus"
/** 用 HTTPS 检出和提交源码的 Maven SCM 连接字符串。 */
val scmConnection = "scm:git:$projectHomepage.git"
/** 维护者的公开姓名。 */
val developerName = "${pomPlaceholder}填写开发者姓名"
/** 维护者的公开邮箱。 */
val developerEmail = "${pomPlaceholder}填写开发者邮箱"

gradlePlugin {
    website = projectHomepage
    vcsUrl = projectHomepage
    plugins {
        create("lombokplus") {
            id = "io.github.icodejoo.lombokplus"
            implementationClass = "io.github.icodejoo.lombokplus.gradle.LombokPlusPlugin"
            displayName = "LombokPlus"
            description = "Configure LombokPlus annotation processing, editor support, and the AGENTS.md guide."
        }
    }
}

/** 复用插件的主发布，Gradle 会附上 Java 组件并单独生成插件标记。 */
val mavenPublication = publishing.publications.register<MavenPublication>("pluginMaven") {
    pom {
        name = "LombokPlus"
        description = "Compile-time field projection for Java classes and records using Lombok."
        url = projectHomepage
        licenses {
            license {
                name = "Apache-2.0"
                url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
            }
        }
        scm {
            url = projectHomepage
            connection = scmConnection
            developerConnection = scmConnection
        }
        developers {
            developer {
                id = "icodejoo"
                name = developerName
                email = developerEmail
            }
        }
    }
}

/** 发布到仓库前检查开发者姓名与邮箱，本地 Maven 干跑可以保留占位值。 */
val verifyPublishMetadata = tasks.register("verifyPublishMetadata") {
    group = "publishing"
    description = "检查发布 POM 的开发者姓名与邮箱是否已填写"
    val placeholder = pomPlaceholder
    val fields = mapOf(
        "pom.developers.name" to developerName,
        "pom.developers.email" to developerEmail
    )
    inputs.properties(fields)
    doLast {
        val incomplete = fields.filterValues { it.isBlank() || it.contains(placeholder) }.keys
        if (incomplete.isNotEmpty()) {
            throw GradleException(
                "发布元数据未填写，请按 PUBLISHING.md 替换 build.gradle.kts 中的占位符：${incomplete.joinToString()}"
            )
        }
    }
}

tasks.named("publish") { dependsOn(verifyPublishMetadata) }
tasks.withType<PublishToMavenRepository>().configureEach { dependsOn(verifyPublishMetadata) }

/** 私钥从环境变量读取，缺省时不注册签名任务。 */
val signingKey = providers.environmentVariable("SIGNING_KEY").orNull?.takeIf { it.isNotBlank() }
signing {
    if (signingKey != null) {
        useInMemoryPgpKeys(signingKey, providers.environmentVariable("SIGNING_PASSWORD").orNull)
        sign(mavenPublication.get())
    }
}

eclipse.classpath.file.whenMerged {
    // Buildship 从 Gradle 的 Eclipse 模型读取 JRE 容器上的模块导出。
    val jre = (this as EclipseClasspathFile).entries.filterIsInstance<Container>()
        .single { it.path.substringBefore('/') == "org.eclipse.jdt.launching.JRE_CONTAINER" }
    jre.entryAttributes["add-exports"] = javacExports.joinToString(":")
}

val moduleJar = tasks.jar.flatMap { it.archiveFile }

val agentFilename = "lombokplus-agent.jar"
val editorAgent = layout.projectDirectory.file(".editor/$agentFilename")

// 编辑器的 OSGi 类加载器从 agent 自身查找 ECJ SPI，测试与安装共用相同字节。
val prepareCompilerTestAgent = tasks.register<PrepareCompilerTestAgent>("prepareCompilerTestAgent") {
    group = "build"
    description = "生成按内容哈希命名的 ECJ 编译器测试代理"
    official.from(lombokBinary)
    extension.set(moduleJar)
    destination.set(layout.buildDirectory.dir("compiler-test-agent"))
}
val testAgent = prepareCompilerTestAgent.flatMap { it.destination }

tasks.register<InstallEditorAgent>("installEditorAgent") {
    group = "build"
    description = "将合并代理安装到 OpenIDEA 使用的稳定路径"
    source.set(testAgent)
    destination.set(editorAgent)
    doNotTrackState("显式安装始终检测稳定路径是否已被 Java 语言服务打开")
}

tasks.test {
    useJUnitPlatform()
    systemProperty("lombokplus.testKitHome", layout.projectDirectory.dir(".gradle/test-kit").asFile.absolutePath)
    jvmArgumentProviders.add(objects.newInstance<CompilerTestPaths>().apply {
        official.from(lombokBinary)
        module.set(moduleJar)
        editor.set(testAgent)
        ecj.from(ecjBinary)
    })
}

/** 为编译器集成测试传递构建产物和编译器位置。 */
abstract class CompilerTestPaths : CommandLineArgumentProvider {
    /** 官方 Lombok jar。 */
    @get:Classpath
    abstract val official: ConfigurableFileCollection

    /** 待验证的模块 jar。 */
    @get:Classpath
    abstract val module: RegularFileProperty

    /** 独立于编辑器安装目录的编译器测试代理。 */
    @get:Classpath
    abstract val editor: DirectoryProperty

    /** Maven Central 解析出的 ECJ 编译器。 */
    @get:Classpath
    abstract val ecj: ConfigurableFileCollection

    /** 在 Gradle 执行测试时解析各个绝对路径。 */
    override fun asArguments(): Iterable<String> = listOf(
        "-Dlombokplus.official=${official.singleFile.absolutePath}",
        "-Dlombokplus.module=${module.get().asFile.absolutePath}",
        "-Dlombokplus.editor=${editor.get().asFile.listFiles().orEmpty().single().absolutePath}",
        "-Dlombokplus.ecj=${ecj.singleFile.absolutePath}"
    )
}

/** 保留官方代理条目，并合并模块类和 ECJ 的 SPI 清单。 */
@CacheableTask
abstract class PrepareCompilerTestAgent : DefaultTask() {
    /** Gradle 解析出的官方 Lombok jar。 */
    @get:Classpath
    abstract val official: ConfigurableFileCollection

    /** 模块自身的 jar。 */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val extension: RegularFileProperty

    /** 只包含当前输入对应的哈希命名代理。 */
    @get:OutputDirectory
    abstract val destination: DirectoryProperty

    /** 先合并再按实际字节的 SHA-256 命名，不在原地重写已存在的代理。 */
    @TaskAction
    fun prepare() {
        val directory = destination.get().asFile.toPath()
        Files.createDirectories(directory)
        val staging = Files.createTempFile(temporaryDir.toPath(), "agent-", ".jar")
        try {
            merge(staging.toFile())
            val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(staging)))
            val target = directory.resolve("lombokplus-agent-$hash.jar")
            if (Files.notExists(target)) Files.move(staging, target, ATOMIC_MOVE)
            Files.list(directory).use { files ->
                files.filter { it != target }.forEach { Files.delete(it) }
            }
        } finally {
            Files.deleteIfExists(staging)
        }
    }

    /** 合并官方代理、扩展类和 ECJ SPI，保留 manifest 与 ShadowClassLoader 标记。 */
    private fun merge(output: File) {
        val eclipseSpi = "META-INF/services/lombok.eclipse.EclipseAnnotationHandler"
        val shadowMarker = "META-INF/ShadowClassLoader"
        ZipFile(official.singleFile).use { base ->
            ZipFile(extension.get().asFile).use { module ->
                check(base.getEntry(eclipseSpi) != null && module.getEntry(shadowMarker) != null)
                ZipOutputStream(output.outputStream().buffered()).use { merged ->
                    for (entry in base.entries()) {
                        merged.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                        base.getInputStream(entry).use { it.copyTo(merged) }
                        if (entry.name == eclipseSpi) {
                            merged.write('\n'.code)
                            module.getInputStream(module.getEntry(eclipseSpi)).use { it.copyTo(merged) }
                        }
                        merged.closeEntry()
                    }
                    for (entry in module.entries()) {
                        val ownPackage = "io/github/icodejoo/lombokplus/"
                        val ownClass = entry.name.startsWith(ownPackage) &&
                            !entry.name.startsWith("${ownPackage}gradle/")
                        val missingMarker = entry.name == shadowMarker && base.getEntry(shadowMarker) == null
                        if (entry.isDirectory || !(ownClass || missingMarker)) continue
                        merged.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                        module.getInputStream(entry).use { it.copyTo(merged) }
                        merged.closeEntry()
                    }
                }
            }
        }
    }
}

/** 显式安装编辑器代理，保留正在使用的文件。 */
abstract class InstallEditorAgent : DefaultTask() {
    /** 测试和编辑器共用的代理内容。 */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val source: DirectoryProperty

    /** OpenIDEA 的 javaagent 路径。 */
    @get:OutputFile
    abstract val destination: RegularFileProperty

    /** 检测占用后原子替换稳定路径，失败时保留原文件。 */
    @TaskAction
    fun install() {
        val target = destination.get().asFile.toPath()
        val input = source.get().asFile.listFiles().orEmpty().single().toPath()
        Files.createDirectories(target.parent)
        val staging = Files.createTempFile(target.parent, "lombokplus-agent-", ".tmp")
        try {
            Files.copy(input, staging, REPLACE_EXISTING)
            if (Files.exists(target)) {
                // 内容相同就无需替换：编辑器正占用该文件时也不应因此失败。
                if (Files.mismatch(staging, target) == -1L) return
                if (System.getProperty("os.name").startsWith("Windows")) {
                    FileChannel.open(target, READ, ExtendedOpenOption.NOSHARE_READ,
                        ExtendedOpenOption.NOSHARE_WRITE, ExtendedOpenOption.NOSHARE_DELETE).use { }
                } else {
                    FileChannel.open(target, WRITE).use { channel ->
                        val lock = channel.tryLock() ?: throw IOException("代理已被锁定")
                        lock.release()
                    }
                }
            }
            Files.move(staging, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (failure: IOException) {
            throw GradleException("无法替换编辑器代理。请先在 OpenIDEA 重启/停止 Java 语言服务，再运行本任务。", failure)
        } finally {
            Files.deleteIfExists(staging)
        }
    }
}
