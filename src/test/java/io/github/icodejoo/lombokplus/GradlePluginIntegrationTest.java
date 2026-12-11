package io.github.icodejoo.lombokplus;

import com.sun.nio.file.ExtendedOpenOption;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 通过真实发布形态的 JAR 检查消费工程、源码集和编辑器代理。 */
class GradlePluginIntegrationTest {
    /** 消费工程应用的插件 ID。 */
    private static final String PLUGIN_ID = "io.github.icodejoo.lombokplus";
    /** 严格的手动安装任务。 */
    private static final String INSTALL_AGENT = "installEditorAgent";
    /** IDE 同步使用的宽松安装任务。 */
    private static final String SYNC_INSTALL_AGENT = INSTALL_AGENT + "OnSync";
    /** 手动调用的 OpenIDEA 配置任务。 */
    private static final String CONFIGURE_IDEA = "configureOpenIdea";
    /** IDE 同步使用的 OpenIDEA 配置任务。 */
    private static final String SYNC_CONFIGURE_IDEA = CONFIGURE_IDEA + "OnSync";
    /** 用 Gradle 属性显式开启工程设置。 */
    private static final String OPEN_IDEA_ENABLED = "-Plombokplus.openidea=true";
    /** 用项目扩展显式开启工程设置。 */
    private static final String OPEN_IDEA_EXTENSION = "lombokplus { writeOpenIdeaSettings = true }\n";
    /** 指定代理输出位置的夹具脚本。 */
    private static final String AGENT_FILE_OVERRIDE =
            "lombokplus { agentFile.set(layout.projectDirectory.file('%s')) }\n";
    /** OpenIDEA 的工程配置文件。 */
    private static final String SETTINGS_PATH = ".openidea/settings.toml";
    /** Java 表和 JVM 参数赋值的标准拼法。 */
    private static final String JAVA_HEADER = "[languages.java]\n";
    /** OpenIDEA 读取 JVM 启动参数的键名。 */
    private static final String VM_KEY = "jdtlsVmArgs";
    /** 生成行使用的赋值前缀。 */
    private static final String VM_ASSIGNMENT = VM_KEY + " = ";
    /** OpenIDEA 的六项内置默认参数，缺少任一项会改变启动配置。 */
    private static final String DEFAULT_VM_ARGUMENTS = "-XX:+UseG1GC -XX:G1PeriodicGCInterval=60000 "
            + "-XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 -Xmx2G -Xms100m";
    /** 表示配置被保留并提示手动设置的诊断。 */
    private static final String SETTINGS_WARNING = "请手动设置 " + VM_KEY;
    /** 已更新项目设置的日志片段。 */
    private static final String SETTINGS_WRITTEN = "已写入";
    /** 现有设置中的普通 Java 键和注释。 */
    private static final String JAVA_SETTING = "jdtlsShared = false # 原有选项\n";
    /** 消费工程用来检查公开 Eclipse 模型的任务名。 */
    private static final String INSPECT_SYNCHRONIZATION = "inspectSynchronization";
    /** 模型夹具报告同步任务的前缀。 */
    private static final String SYNCHRONIZATION_LABEL = "synchronization tasks=";
    /** 打印 Eclipse 同步任务的路径，便于断言注册结果。 */
    private static final String SYNCHRONIZATION_SCRIPT = """
            tasks.register('%s') {
                doLast {
                    def tasks = eclipse.synchronizationTasks.getDependencies(null)*.path
                    println('%s' + tasks.sort().join(','))
                }
            }
            """.formatted(INSPECT_SYNCHRONIZATION, SYNCHRONIZATION_LABEL);
    /** 模型中出现安装任务时的报告片段。 */
    private static final String INSTALL_SYNCHRONIZATION = SYNCHRONIZATION_LABEL + ":" + SYNC_INSTALL_AGENT;
    /** 主源码集的默认 Java 源码根。 */
    private static final String MAIN_JAVA = "src/main/java";
    /** 测试源码集的默认 Java 源码根。 */
    private static final String TEST_JAVA = "src/test/java";
    /** 夹具使用目录或文件模拟 Git 元数据入口。 */
    private static final String GIT_ENTRY = ".git";
    /** Git 的元数据目录，即使没有索引也用它隔离普通夹具。 */
    private static final String GIT_INFO = GIT_ENTRY + "/info";
    /** 夹具使用的 Git 本地排除文件。 */
    private static final String GIT_EXCLUDE = GIT_INFO + "/exclude";
    /** 手工构造的索引文件，不依赖本机 Git 可执行文件。 */
    private static final String GIT_INDEX = GIT_ENTRY + "/index";
    /** 夹具设置文件的根锚定排除规则。 */
    private static final String EXCLUDE_RULE = "/" + SETTINGS_PATH;
    /** 目标已存在但不是 Lombok 代理时的诊断片段。 */
    private static final String REFUSED_OVERWRITE = "目标不是 Lombok 代理 JAR";
    /** 宽松模式继续执行时应输出的中文诊断。 */
    private static final String INSTALL_WARNING = "未安装 LombokPlus 编辑器代理";
    /** 目录逃逸时必须拒绝的诊断片段。 */
    private static final String OUTSIDE_ROOT = "目录的真实路径位于 Gradle 根项目外";
    /** 没有项目级 Git 元数据时的诊断。 */
    private static final String NO_REPOSITORY = "未找到 Git 仓库，跳过本地排除规则";
    /** 夹具指定插件来源的 Gradle 项目属性。 */
    private static final String TEST_JAR_PROPERTY = "lombokplusTestJar";
    /** 为回退用例提供未经修改的第二个 buildscript 制品。 */
    private static final String ORIGINAL_JAR_PROPERTY = "lombokplusOriginalTestJar";
    /** TestKit 工程使用的 Groovy 构建脚本。 */
    private static final String BUILD_SCRIPT = "build.gradle";
    /** TestKit 工程使用的 Groovy 设置脚本。 */
    private static final String SETTINGS_SCRIPT = "settings.gradle";
    /** 用于嵌套测试的工程目录。 */
    private static final String NESTED_PROJECT = "consumer";
    /** 测试代理使用的默认文件名。 */
    private static final String AGENT_FILENAME = "lombokplus-agent.jar";
    /** 官方代理 ZIP 中必须保留的启动类条目。 */
    private static final String LOMBOK_AGENT_CLASS = "lombok/launch/Agent.class";
    /** 参数中指定插件代理的固定前缀。 */
    private static final String AGENT_ARGUMENT = "-javaagent:";
    /** 参数中指定源码根的固定前缀。 */
    private static final String ROOTS_ARGUMENT = "-Dlombokplus.sourceRoots=";
    /** 测试文本默认使用 LF。 */
    private static final String LF = "\n";
    /** 显式构造 Windows 测试文本所用的行尾。 */
    private static final String CRLF = "\r\n";
    /** 使用方已声明的官方 Lombok 坐标。 */
    private static final String LOMBOK_COORDINATE = "org.projectlombok:lombok:";
    /** 用于检测 Lombok 自身与扩展合并顺序的 ECJ SPI。 */
    private static final String ECLIPSE_SPI = "META-INF/services/lombok.eclipse.EclipseAnnotationHandler";
    /** 被放到处理器路径上的真实主 JAR。 */
    private static final Path MODULE_JAR = Path.of(System.getProperty("lombokplus.module"));
    /** Maven 解析得到的真实 Lombok，作为测试 Maven 仓库的种子。 */
    private static final Path OFFICIAL_JAR = Path.of(System.getProperty("lombokplus.official"));
    /** Gradle 嵌套构建和其守护进程使用的工作区缓存。 */
    private static final Path TEST_KIT_HOME = Path.of(System.getProperty("lombokplus.testKitHome"));
    /** 本地 Maven 仓库放在工作区，避免 Windows 编译守护进程阻碍 JUnit 删除临时项目。 */
    private static final Path FIXTURE_REPOSITORY = TEST_KIT_HOME.resolve("fixture-repository");
    /** 安装成功时应提示一次的 OpenIDEA 配置。 */
    private static final String FIRST_RUN_HINT = "首次需在 OpenIDEA 全局设置里添加 -javaagent:";
    /** Windows 文件彻底独占时仍应正常结束的提示。 */
    private static final String OCCUPIED = "代理文件正被 Java 语言服务占用，请先停止它再运行 " + INSTALL_AGENT;
    /** 验证用户声明的版本不会被扩展默认值替换。 */
    private static final String UNAVAILABLE_VERSION = "0.0.0";
    /** 样例 main 读到生成组件的预期值。 */
    private static final String PROJECTION_OUTPUT = "Projection OK: 42 Ada";
    /** 检查配置缓存下安装或编译仍可运行。 */
    private static final String CONFIGURATION_CACHE = "--configuration-cache";
    /** 主源码集的名称。 */
    private static final String MAIN_SOURCE_SET = "main";
    /** 主源码集的示例类型。 */
    private static final String MAIN_PROJECTION = "MainProjection";
    /** 额外源码集的名称。 */
    private static final String SMOKE_SOURCE_SET = "smoke";
    /** 额外源码集的示例类型。 */
    private static final String SMOKE_PROJECTION = "SmokeProjection";
    /** 运行生成的投影工厂的消费工程任务。 */
    private static final String VERIFY_PROJECTION = "verifyProjection";
    /** 每个用例拥有独立项目、仓库和代理目标。 */
    @TempDir
    Path root;

    /** 使用生成的工厂和别名访问器，验证一行启用的主源码集。 */
    @Test
    void compilesAndRunsMainProjection() throws IOException {
        project(runProjection(MAIN_SOURCE_SET, MAIN_PROJECTION));
        projection(MAIN_SOURCE_SET, MAIN_PROJECTION);
        var result = run("compileJava", VERIFY_PROJECTION, CONFIGURATION_CACHE);
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileJava").getOutcome(), result.getOutput());
        assertTrue(result.getOutput().contains(PROJECTION_OUTPUT), result.getOutput());
    }

    /** 验证测试和后来添加的源码集各自获得注解和处理器。 */
    @Test
    void compilesTestAndAdditionalSourceSets() throws IOException {
        project("sourceSets { " + SMOKE_SOURCE_SET + " }\n" + runProjection(SMOKE_SOURCE_SET, SMOKE_PROJECTION));
        projection("test", "TestProjection");
        projection(SMOKE_SOURCE_SET, SMOKE_PROJECTION);
        var result = run("compileTestJava", VERIFY_PROJECTION);
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileTestJava").getOutcome(), result.getOutput());
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileSmokeJava").getOutcome(), result.getOutput());
        assertTrue(result.getOutput().contains(PROJECTION_OUTPUT), result.getOutput());
    }

    /** 校验已有依赖的声明数、版本、实际文件次序和安装任务使用的解析结果。 */
    @Test
    void keepsExplicitLombokFirstAndDoesNotAddAnother() throws IOException {
        String version = Projection.TESTED_LOMBOK_VERSION;
        project("""
                lombokplus { lombokVersion = '%s' }
                dependencies {
                    compileOnly '%s'
                    annotationProcessor '%s'
                }
                tasks.register('inspectDependencies') {
                    doLast {
                        [configurations.compileOnly, configurations.annotationProcessor].each { configuration ->
                            def versions = configuration.allDependencies
                                .findAll { it.group == 'org.projectlombok' && it.name == 'lombok' }*.version
                            println(configuration.name + ' Lombok declarations=' + versions)
                        }
                        println('processor path=' + configurations.annotationProcessor.files*.name.join(','))
                    }
                }
                """.formatted(UNAVAILABLE_VERSION, LOMBOK_COORDINATE + version, LOMBOK_COORDINATE + version));
        var result = run("inspectDependencies", INSTALL_AGENT);
        assertTrue(result.getOutput().contains("compileOnly Lombok declarations=[" + version + "]"), result.getOutput());
        assertTrue(result.getOutput().contains("annotationProcessor Lombok declarations=[" + version + "]"), result.getOutput());
        String processorPath = "processor path=" + OFFICIAL_JAR.getFileName() + "," + MODULE_JAR.getFileName();
        assertTrue(result.getOutput().lines().anyMatch(processorPath::equals), result.getOutput());
        assertAgent(agentFile());
    }

    /** 同时校验插件安装产物、仓库编译器代理、幂等和临时文件清理。 */
    @Test
    void installsSameAgentAsRepositoryAndKeepsTimestampOnRerun() throws IOException {
        project("");
        var first = run(INSTALL_AGENT, CONFIGURATION_CACHE);
        assertEquals(TaskOutcome.SUCCESS, first.task(":" + INSTALL_AGENT).getOutcome(), first.getOutput());
        var agent = agentFile();
        Path repositoryAgent = Path.of(System.getProperty("lombokplus.editor"));
        assertAgent(agent);
        assertAgent(repositoryAgent);
        assertEquals(-1L, Files.mismatch(repositoryAgent, agent), "两套合并实现应生成相同字节");
        assertTrue(first.getOutput().contains(FIRST_RUN_HINT + agent), first.getOutput());
        var bytes = Files.readAllBytes(agent);
        var modified = Files.getLastModifiedTime(agent);

        var second = run(INSTALL_AGENT, CONFIGURATION_CACHE);
        assertEquals(TaskOutcome.SUCCESS, second.task(":" + INSTALL_AGENT).getOutcome(), second.getOutput());
        assertTrue(second.getOutput().contains("Reusing configuration cache"), second.getOutput());
        assertFalse(second.getOutput().contains(FIRST_RUN_HINT), second.getOutput());
        assertArrayEquals(bytes, Files.readAllBytes(agent));
        assertEquals(modified, Files.getLastModifiedTime(agent));
        assertNoStagingFiles();
    }

    /** 主处理器路径缺少 Lombok 时解析备用配置，扩展路径覆盖 Gradle 属性。 */
    @Test
    void resolvesFallbackWhenProcessorPathHasNoLombok() throws IOException {
        project("""
                lombokplus { agentFile.set(layout.projectDirectory.file('override/other.jar')) }
                configurations.annotationProcessor.exclude(group: 'org.projectlombok', module: 'lombok')
                dependencies { annotationProcessor 'example:missing-processor:1' }
                """);
        var result = run(INSTALL_AGENT, CONFIGURATION_CACHE);
        assertEquals(TaskOutcome.SUCCESS, result.task(":" + INSTALL_AGENT).getOutcome(), result.getOutput());
        assertAgent(root.resolve("override/other.jar"));
        assertFalse(Files.exists(agentFile()));
    }

    /** 仓库离线且配置的版本缺失时，安装诊断不会使同步构建失败。 */
    @Test
    void reportsMissingLombokWithoutFailingSync() throws IOException {
        project("lombokplus { lombokVersion = '%s' }".formatted(UNAVAILABLE_VERSION));
        var result = run(INSTALL_AGENT, CONFIGURATION_CACHE);
        assertEquals(TaskOutcome.SUCCESS, result.task(":" + INSTALL_AGENT).getOutcome(), result.getOutput());
        assertTrue(result.getOutput().contains("无法解析官方 Lombok JAR"), result.getOutput());
        assertFalse(Files.exists(agentFile()));
    }

    /** Windows 上实测共享读取和完全独占两种句柄，不动正在使用的原文件。 */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void keepsAgentWhenWindowsFileIsInUse() throws IOException {
        project("");
        run(INSTALL_AGENT);
        var agent = agentFile();
        var modified = Files.getLastModifiedTime(agent);
        try (var ignored = FileChannel.open(agent, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_WRITE,
                ExtendedOpenOption.NOSHARE_DELETE)) {
            var result = run(INSTALL_AGENT);
            assertFalse(result.getOutput().contains(OCCUPIED), result.getOutput());
            assertEquals(modified, Files.getLastModifiedTime(agent));
        }

        byte[] original = "existing agent bytes".getBytes(StandardCharsets.UTF_8);
        Files.write(agent, original);
        modified = Files.getLastModifiedTime(agent);
        try (var ignored = FileChannel.open(agent, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_READ,
                ExtendedOpenOption.NOSHARE_WRITE, ExtendedOpenOption.NOSHARE_DELETE)) {
            var result = run(INSTALL_AGENT);
            assertEquals(TaskOutcome.SUCCESS, result.task(":" + INSTALL_AGENT).getOutcome(), result.getOutput());
            assertTrue(result.getOutput().contains(OCCUPIED), result.getOutput());
        }
        assertArrayEquals(original, Files.readAllBytes(agent));
        assertEquals(modified, Files.getLastModifiedTime(agent));
        assertNoStagingFiles();
    }

    /** 需要替换旧的有效代理时，两个安装任务都识别 Windows 删除共享冲突。 */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void bothInstallModesWarnWhenValidAgentIsOccupied() throws IOException {
        project("");
        var agent = Files.createDirectories(agentFile().getParent()).resolve(AGENT_FILENAME);
        Files.copy(OFFICIAL_JAR, agent);
        try (var ignored = FileChannel.open(agent, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE)) {
            var result = run(INSTALL_AGENT, SYNC_INSTALL_AGENT);
            assertEquals(TaskOutcome.SUCCESS, result.task(":" + INSTALL_AGENT).getOutcome(), result.getOutput());
            assertEquals(TaskOutcome.SUCCESS, result.task(":" + SYNC_INSTALL_AGENT).getOutcome(), result.getOutput());
            assertEquals(2, result.getOutput().lines().filter(line -> line.contains(OCCUPIED)).count(), result.getOutput());
        }
        assertEquals(-1L, Files.mismatch(OFFICIAL_JAR, agent));
        assertNoStagingFiles();
    }

    /** 相同非法目标使手动配置依赖的安装失败，IDE 同步依赖的宽松安装继续。 */
    @Test
    void strictInstallFailsButSynchronizationContinuesForInvalidParent() throws IOException {
        project(OPEN_IDEA_EXTENSION);
        String original = "文件不能用作目录";
        Files.writeString(agentFile().getParent(), original);
        var strict = runAndFail(CONFIGURE_IDEA);
        assertEquals(TaskOutcome.FAILED, strict.task(":" + INSTALL_AGENT).getOutcome(), strict.getOutput());
        assertNull(strict.task(":" + CONFIGURE_IDEA), strict.getOutput());
        assertTrue(strict.getOutput().contains(INSTALL_WARNING), strict.getOutput());

        var sync = run(SYNC_CONFIGURE_IDEA, CONFIGURATION_CACHE);
        assertEquals(TaskOutcome.SUCCESS, sync.task(":" + SYNC_INSTALL_AGENT).getOutcome(), sync.getOutput());
        assertEquals(TaskOutcome.SUCCESS, sync.task(":" + SYNC_CONFIGURE_IDEA).getOutcome(), sync.getOutput());
        assertNull(sync.task(":" + INSTALL_AGENT), sync.getOutput());
        assertTrue(sync.getOutput().contains(INSTALL_WARNING), sync.getOutput());
        assertTrue(sync.getOutput().contains(SETTINGS_WARNING), sync.getOutput());
        assertEquals(original, Files.readString(agentFile().getParent()));
        assertFalse(Files.exists(settingsFile()));
    }

    /** 已有非 ZIP 或与 Lombok 无关的 ZIP 都不能被任一安装任务覆盖。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void protectsUnrelatedExistingAgentTargets(boolean zip) throws IOException {
        project("");
        Files.createDirectories(agentFile().getParent());
        if (zip) {
            Files.copy(MODULE_JAR, agentFile());
        } else {
            Files.writeString(agentFile(), "已有文件");
        }
        var original = Files.readAllBytes(agentFile());
        var strict = runAndFail(INSTALL_AGENT);
        assertEquals(TaskOutcome.FAILED, strict.task(":" + INSTALL_AGENT).getOutcome(), strict.getOutput());
        assertTrue(strict.getOutput().contains(REFUSED_OVERWRITE), strict.getOutput());
        var sync = run(SYNC_CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertEquals(TaskOutcome.SUCCESS, sync.task(":" + SYNC_INSTALL_AGENT).getOutcome(), sync.getOutput());
        assertTrue(sync.getOutput().contains(REFUSED_OVERWRITE), sync.getOutput());
        assertArrayEquals(original, Files.readAllBytes(agentFile()));
        assertFalse(Files.exists(settingsFile()));
        assertNoStagingFiles();
    }

    /** 合并读不到必要的 SPI 时，手动安装失败，同步告警且也不会生成残缺文件。 */
    @Test
    void treatsAgentMergeFailuresAsStrictOrLenient() throws IOException {
        String incomplete = "incomplete.jar";
        project("""
                ['%s', '%s'].each { name ->
                    tasks.named(name) { extensionJar.set(layout.projectDirectory.file('%s')) }
                }
                """.formatted(INSTALL_AGENT, SYNC_INSTALL_AGENT, incomplete));
        Files.copy(OFFICIAL_JAR, root.resolve(incomplete));
        var strict = runAndFail(INSTALL_AGENT);
        assertEquals(TaskOutcome.FAILED, strict.task(":" + INSTALL_AGENT).getOutcome(), strict.getOutput());
        String reason = "缺少合并代理所需的 SPI 或 ShadowClassLoader 标记";
        assertTrue(strict.getOutput().contains(reason), strict.getOutput());
        var sync = run(SYNC_INSTALL_AGENT);
        assertEquals(TaskOutcome.SUCCESS, sync.task(":" + SYNC_INSTALL_AGENT).getOutcome(), sync.getOutput());
        assertTrue(sync.getOutput().contains(reason), sync.getOutput());
        try (var files = Files.list(agentFile().getParent())) {
            assertEquals(0, files.count());
        }
    }

    /** 非 jar 路径必须在创建文件或目录前报错。 */
    @Test
    void rejectsAgentFileWithWrongExtension() throws IOException {
        String invalid = "invalid/agent.zip";
        project(AGENT_FILE_OVERRIDE.formatted(invalid));
        var result = runAndFail(INSTALL_AGENT);
        assertEquals(TaskOutcome.FAILED, result.task(":" + INSTALL_AGENT).getOutcome(), result.getOutput());
        assertTrue(result.getOutput().contains("agentFile 必须以 .jar 结尾"), result.getOutput());
        assertFalse(Files.exists(root.resolve(invalid).getParent()));
    }

    /** 插桩夹具必须回退到原制品，原制品缺失时在配置阶段失败。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void usesOriginalJarOrRejectsGradleReferenceInProcessorPackage(boolean originalAvailable) throws IOException {
        project("");
        Path modifiedJar = root.resolve("instrumented-" + MODULE_JAR.getFileName());
        String entry = GradleReferenceFixture.class.getName().replace('.', '/') + ".class";
        try (var original = new JarFile(MODULE_JAR.toFile());
                var output = new ZipOutputStream(Files.newOutputStream(modifiedJar))) {
            for (var item : original.stream().toList()) {
                output.putNextEntry(new ZipEntry(item.getName()));
                try (var input = original.getInputStream(item)) {
                    input.transferTo(output);
                }
                output.closeEntry();
            }
            output.putNextEntry(new ZipEntry(entry));
            try (var input = GradleReferenceFixture.class.getResourceAsStream("/" + entry)) {
                assertNotNull(input);
                input.transferTo(output);
            }
            output.closeEntry();
        }
        if (originalAvailable) {
            var result = runner(modifiedJar, INSTALL_AGENT, "-P" + ORIGINAL_JAR_PROPERTY + "=" + MODULE_JAR).build();
            assertEquals(TaskOutcome.SUCCESS, result.task(":" + INSTALL_AGENT).getOutcome(), result.getOutput());
            assertAgent(agentFile());
            assertEquals(-1L, Files.mismatch(Path.of(System.getProperty("lombokplus.editor")), agentFile()));
        } else {
            var result = runner(modifiedJar, INSTALL_AGENT).buildAndFail();
            assertTrue(result.getOutput().contains("拿到了被 Gradle 插桩的 LombokPlus 副本"), result.getOutput());
            assertTrue(result.getOutput().contains("请使用默认的 Gradle 配置运行，或反馈问题"), result.getOutput());
            assertFalse(Files.exists(agentFile()));
        }
    }

    /** 用真实的 JVM 类型描述符模拟处理器类中出现的 Gradle 引用。 */
    private static final class GradleReferenceFixture {
        /** 此字段仅用于把 Gradle 类型描述符写入夹具 class 文件。 */
        private GradleRunner reference;
    }

    /** 从公开 Eclipse 模型确认 Buildship 导入和同步时可找到安装任务。 */
    @Test
    void registersEclipseSynchronizationTask() throws IOException {
        project(SYNCHRONIZATION_SCRIPT);
        var result = run(INSPECT_SYNCHRONIZATION, CONFIGURE_IDEA);
        assertTrue(result.getOutput().lines().anyMatch(INSTALL_SYNCHRONIZATION::equals),
                result.getOutput());
        assertFalse(Files.exists(agentFile()));
        assertNull(result.task(":" + INSTALL_AGENT), result.getOutput());
        assertFalse(Files.exists(settingsFile().getParent()));
        assertTrue(result.getOutput().contains("OpenIDEA 自动配置已关闭"), result.getOutput());
    }

    /** 扩展开启时注册两项同步任务，先安装代理再生成参数，并按源码集顺序去重。 */
    @Test
    void createsSettingsAndRegistersSynchronizationAfterAgentInstall() throws IOException {
        String customJava = "extra/java";
        String customAgent = "override/editor.jar";
        project(OPEN_IDEA_EXTENSION + SYNCHRONIZATION_SCRIPT + AGENT_FILE_OVERRIDE.formatted(customAgent) + """
                sourceSets {
                    main.java.srcDir 'missing/java'
                    smoke { java.srcDirs = ['%s', '%s'] }
                }
                """.formatted(customJava, MAIN_JAVA));
        var main = Files.createDirectories(root.resolve(MAIN_JAVA));
        var test = Files.createDirectories(root.resolve(TEST_JAVA));
        var extra = Files.createDirectories(root.resolve(customJava));

        var result = run(INSPECT_SYNCHRONIZATION, CONFIGURE_IDEA);
        assertTrue(result.getOutput().lines().anyMatch(
                (SYNCHRONIZATION_LABEL + ":" + SYNC_CONFIGURE_IDEA + ",:" + SYNC_INSTALL_AGENT)::equals), result.getOutput());
        assertEquals(TaskOutcome.SUCCESS, result.task(":" + INSTALL_AGENT).getOutcome(), result.getOutput());
        assertEquals(TaskOutcome.SUCCESS, result.task(":" + CONFIGURE_IDEA).getOutcome(), result.getOutput());
        assertTrue(result.getTasks().indexOf(result.task(":" + INSTALL_AGENT))
                < result.getTasks().indexOf(result.task(":" + CONFIGURE_IDEA)), result.getOutput());
        assertNull(result.task(":" + SYNC_INSTALL_AGENT), result.getOutput());
        var agent = root.resolve(customAgent);
        assertAgent(agent);
        assertFalse(Files.exists(agentFile()));
        // Gradle 的源码集容器在这个工程中的遍历顺序为 main、smoke、test。
        assertEquals(JAVA_HEADER + newArgumentLine(agent, main, extra, test) + LF,
                Files.readString(settingsFile()));
        assertTrue(result.getOutput().contains("需要在 OpenIDEA 重启一次 Java 语言服务"), result.getOutput());
    }

    /** 两个子项目共享根设置，源码还包含只应用 Java 插件的根项目。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void writesOneRootSettingsWithAllJavaProjects(boolean differentAgentFiles) throws IOException {
        String alpha = "alpha";
        String zebra = "zebra";
        var first = Files.createDirectories(root.resolve(alpha));
        var second = Files.createDirectories(root.resolve(zebra));
        project("");
        Files.writeString(root.resolve(SETTINGS_SCRIPT), "include '%s', '%s'".formatted(zebra, alpha) + LF,
                StandardOpenOption.APPEND);
        Files.writeString(root.resolve(BUILD_SCRIPT), "plugins { id 'java' }" + LF);
        String override = "custom/editor.jar";
        consumerScript(first, differentAgentFiles ? AGENT_FILE_OVERRIDE.formatted(override) : "");
        consumerScript(second, "");
        var rootSource = Files.createDirectories(root.resolve(MAIN_JAVA));
        var alphaMain = Files.createDirectories(first.resolve(MAIN_JAVA));
        var alphaTest = Files.createDirectories(first.resolve(TEST_JAVA));
        var zebraMain = Files.createDirectories(second.resolve(MAIN_JAVA));
        var zebraTest = Files.createDirectories(second.resolve(TEST_JAVA));
        var sharedAgent = differentAgentFiles ? first.resolve(override) : agentFile();

        var initial = run(":" + zebra + ":" + CONFIGURE_IDEA, OPEN_IDEA_ENABLED, CONFIGURATION_CACHE);
        assertTrue(initial.getOutput().contains(SETTINGS_WRITTEN), initial.getOutput());
        assertAgent(sharedAgent);
        var expected = JAVA_HEADER + newArgumentLine(sharedAgent, rootSource, alphaMain, alphaTest, zebraMain, zebraTest) + LF;
        assertEquals(expected, Files.readString(settingsFile()));

        var next = run(":" + alpha + ":" + CONFIGURE_IDEA, ":" + zebra + ":" + CONFIGURE_IDEA,
                OPEN_IDEA_ENABLED, CONFIGURATION_CACHE, "--parallel");
        assertFalse(next.getOutput().contains(SETTINGS_WRITTEN), next.getOutput());
        assertEquals(expected, Files.readString(settingsFile()));
        assertEquals(EXCLUDE_RULE + LF, Files.readString(root.resolve(GIT_EXCLUDE)));
        assertFalse(Files.exists(first.resolve(SETTINGS_PATH).getParent()));
        assertFalse(Files.exists(second.resolve(SETTINGS_PATH).getParent()));
    }

    /** Gradle 属性显式为 false 时，覆盖扩展的 true，且不触发代理安装。 */
    @Test
    void gradlePropertyOverridesEnabledExtension() throws IOException {
        project(OPEN_IDEA_EXTENSION + SYNCHRONIZATION_SCRIPT);
        var result = run(INSPECT_SYNCHRONIZATION, CONFIGURE_IDEA, "-Plombokplus.openidea=false");
        assertTrue(result.getOutput().lines().anyMatch(INSTALL_SYNCHRONIZATION::equals), result.getOutput());
        assertNull(result.task(":" + INSTALL_AGENT), result.getOutput());
        assertFalse(Files.exists(settingsFile().getParent()));
        assertTrue(result.getOutput().contains(OPEN_IDEA_ENABLED), result.getOutput());
    }

    /** 没有 Java 表时逐字节保留已有内容，并保留无末尾换行的风格。 */
    @Test
    void appendsMissingJavaTableWithoutChangingExistingText() throws IOException {
        project("");
        String original = "# 原有注释\n[languages.kotlin]\nother = true # 保留";
        writeSettings(original);
        run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertArrayEquals((original + LF + LF + JAVA_HEADER + newArgumentLine(agentFile()))
                .getBytes(StandardCharsets.UTF_8), Files.readAllBytes(settingsFile()));
    }

    /** 注释中的假表头保持原样，真正设置值中的 Unicode 转义保留其参数值。 */
    @Test
    void ignoresCommentHeadersAndPreservesUnicodeArgumentValue() throws IOException {
        project("");
        String comment = "# [languages.java] 这行只是注释" + LF;
        String prefix = comment + "[languages.kotlin]" + LF + "other = true" + LF + JAVA_HEADER;
        String raw = "-Dname=" + "\\" + "u4E2D";
        writeSettings(prefix + VM_ASSIGNMENT + "\"" + raw + "\"" + LF);
        run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertEquals(prefix + VM_ASSIGNMENT + "\"-Dname=中 " + pluginArguments(agentFile()) + "\"" + LF,
                Files.readString(settingsFile()));
    }

    /** 更换自定义文件名会保留旧代理和类似默认名的外部代理，再追加新代理。 */
    @Test
    void preservesOldCustomAgentsWhenAgentFilenameChanges() throws IOException {
        String custom = "override/current.jar";
        project(AGENT_FILE_OVERRIDE.formatted(custom));
        Path agent = root.resolve(custom);
        String retained = AGENT_ARGUMENT + "/alternate/previous.jar " + AGENT_ARGUMENT + "/other/not-" + AGENT_FILENAME;
        String oldDefault = AGENT_ARGUMENT + "/alternate/" + AGENT_FILENAME;
        writeSettings(JAVA_HEADER + VM_ASSIGNMENT + "\"" + retained + " " + oldDefault + "\"" + LF);
        run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertEquals(JAVA_HEADER + VM_ASSIGNMENT + "\"" + retained + " " + pluginArguments(agent) + "\"" + LF,
                Files.readString(settingsFile()));
    }

    /** 在表的最后一条完整键值之后插入，保留原有注释、其余表、行尾和末尾换行。 */
    @ParameterizedTest
    @ValueSource(strings = {LF, CRLF})
    void insertsKeyAfterExistingValuesAndPreservesLineEndings(String newline) throws IOException {
        project("");
        String before = "# 编辑器设置\n" + JAVA_HEADER + JAVA_SETTING + """
                patterns = [
                    '# []', # 数组内注释
                ]
                """;
        String after = """

                # 其他语言表的注释
                [languages.kotlin]
                notes = '''
                [languages.java]
                jdtlsVmArgs = "这行在字符串里"
                '''
                """;
        writeSettings((before + after).replace(LF, newline));
        run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertArrayEquals((before + newArgumentLine(agentFile()) + LF + after)
                .replace(LF, newline).getBytes(StandardCharsets.UTF_8), Files.readAllBytes(settingsFile()));
    }

    /** 标准和自定义代理名都能替换旧参数，保留用户参数、转义和注释，且第二次不落盘。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void replacesOnlyOldPluginArgumentsAndKeepsTimestamp(boolean customAgentName) throws IOException {
        String override = "agent/custom.jar";
        project(customAgentName ? AGENT_FILE_OVERRIDE.formatted(override) : "");
        Path agent = customAgentName ? root.resolve(override) : agentFile();
        var source = Files.createDirectories(root.resolve(MAIN_JAVA));
        String head = JAVA_HEADER + "\t" + VM_KEY + " \t=  \"";
        String user = "-Xmx4G -Dfoo=bar  -Dname=\\\"two  words #\\\" -Dpath=C:\\\\tmp -javaagent:/other/agent.jar";
        String tail = "\" \t# 保留行尾\n" + JAVA_SETTING;
        String oldAgent = " " + AGENT_ARGUMENT + "/previous/" + AGENT_FILENAME;
        writeSettings(head + user + oldAgent + " " + ROOTS_ARGUMENT + "/previous/src" + oldAgent + tail);
        var first = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED, CONFIGURATION_CACHE);
        assertTrue(first.getOutput().contains(SETTINGS_WRITTEN), first.getOutput());
        var expected = (head + user + " " + pluginArguments(agent, source) + tail)
                .getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(expected, Files.readAllBytes(settingsFile()));

        // 用历史时间戳区分真正的未写入和快速重写相同字节。
        Files.setLastModifiedTime(settingsFile(), FileTime.from(Instant.EPOCH.plusSeconds(1_000_000_000L)));
        var modified = Files.getLastModifiedTime(settingsFile());
        var second = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED, CONFIGURATION_CACHE);
        assertTrue(second.getOutput().contains("Reusing configuration cache"), second.getOutput());
        assertFalse(second.getOutput().contains(SETTINGS_WRITTEN), second.getOutput());
        assertArrayEquals(expected, Files.readAllBytes(settingsFile()));
        assertEquals(modified, Files.getLastModifiedTime(settingsFile()));
    }

    /** 非标准写法和重复键都必须保留原始字节，并提示应填的完整参数。 */
    @ParameterizedTest
    @ValueSource(strings = {
            JAVA_HEADER + VM_ASSIGNMENT + "'-Xmx4G'\n",
            JAVA_HEADER + VM_ASSIGNMENT + "\"\"\"\n-Xmx4G\n\"\"\"\n",
            JAVA_HEADER + VM_ASSIGNMENT + "[\"-Xmx4G\"]\n",
            JAVA_HEADER + VM_ASSIGNMENT + "\"-Xmx4G\"\n" + VM_ASSIGNMENT + "\"-Xms100m\"\n",
            "[languages.kotlin]\n" + VM_ASSIGNMENT + "\"-Xmx4G\"\n",
            "[languages . \"java\"]\n" + JAVA_SETTING,
            "languages.java." + VM_ASSIGNMENT + "\"-Xmx4G\"\n",
            "\uFEFF" + JAVA_HEADER + VM_ASSIGNMENT + "\"-Xmx4G\"" + LF,
            "[[languages.java]]" + LF + JAVA_SETTING,
            "[languages]" + LF + "java = { jdtlsShared = false }" + LF,
            "[languages.java]" + CRLF + JAVA_SETTING
    })
    void warnsWithoutEditingUnsupportedSettings(String original) throws IOException {
        project("");
        writeSettings(original);
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertTrue(result.getOutput().contains(SETTINGS_WARNING), result.getOutput());
        assertTrue(result.getOutput().contains(DEFAULT_VM_ARGUMENTS + " " + pluginArguments(agentFile())),
                result.getOutput());
        assertArrayEquals(original.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(settingsFile()));
        assertFalse(Files.exists(root.resolve(GIT_EXCLUDE)));
    }

    /** 源码根或代理路径含空格时仍安装代理，但不会创建设置。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void warnsWhenPathContainsSpaces(boolean agentHasSpaces) throws IOException {
        String directory = "with spaces";
        String spacedAgent = directory + "/" + agentFile().getFileName();
        if (agentHasSpaces) {
            project(AGENT_FILE_OVERRIDE.formatted(spacedAgent));
        } else {
            project("sourceSets.main.java.srcDir('" + directory + "')");
            Files.createDirectories(root.resolve(directory));
        }
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertAgent(agentHasSpaces ? root.resolve(spacedAgent) : agentFile());
        assertTrue(result.getOutput().contains("路径或源码根含空白字符"), result.getOutput());
        assertFalse(Files.exists(settingsFile().getParent()));
    }

    /** 根项目无论是否嵌套都只补自己的排除文件，重复写入时不添加第二条。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void addsLocalGitExcludeWithoutChangingGitIgnore(boolean nested) throws IOException {
        Path outsideExclude = root.resolve(GIT_EXCLUDE);
        String outsideRule = "外层仓库保持原样" + LF;
        if (nested) {
            Files.createDirectories(outsideExclude.getParent());
            Files.writeString(outsideExclude, outsideRule);
            root = Files.createDirectories(root.resolve(NESTED_PROJECT));
        }
        var exclude = root.resolve(GIT_EXCLUDE);
        var ignore = root.resolve(".gitignore");
        byte[] originalIgnore = "kept/\r\n".getBytes(StandardCharsets.UTF_8);
        project("");
        String prefix = nested ? "# 已有本地规则" + CRLF + "kept/" : "";
        if (nested) {
            Files.writeString(exclude, prefix);
        }
        Files.write(ignore, originalIgnore);

        var first = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertTrue(first.getOutput().contains("未找到 Git 索引"), first.getOutput());
        String expected = (nested ? prefix + CRLF : "") + EXCLUDE_RULE + (nested ? CRLF : LF);
        assertEquals(expected, Files.readString(exclude));
        writeSettings(JAVA_HEADER + JAVA_SETTING);
        var repeated = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertTrue(repeated.getOutput().contains(SETTINGS_WRITTEN), repeated.getOutput());
        assertEquals(expected, Files.readString(exclude));
        assertArrayEquals(originalIgnore, Files.readAllBytes(ignore));
        if (nested) {
            assertEquals(outsideRule, Files.readString(outsideExclude));
        }
    }

    /** 索引中只有完整同名条目才会拦截写入，已有受控设置和排除文件均保持原字节。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void checksGitIndexForExactTrackedPath(boolean tracked) throws Exception {
        project("");
        String original = JAVA_HEADER + JAVA_SETTING;
        writeSettings(original);
        String localRule = "already-local/";
        var exclude = root.resolve(GIT_EXCLUDE);
        Files.writeString(exclude, localRule);
        var paths = new ArrayList<>(List.of("prefix/" + SETTINGS_PATH, SETTINGS_PATH + ".bak"));
        if (tracked) {
            paths.add(SETTINGS_PATH);
        }
        writeIndex(root, paths);
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        if (tracked) {
            assertSettingsWriteWarning(result);
            assertTrue(result.getOutput().contains("该文件已受 Git 版本控制，写入本机路径会污染仓库"),
                    result.getOutput());
            assertTrue(result.getOutput().contains(DEFAULT_VM_ARGUMENTS + " " + pluginArguments(agentFile())),
                    result.getOutput());
            assertUnchangedSettings(original);
            assertEquals(localRule, Files.readString(exclude));
        } else {
            assertEquals(original + newArgumentLine(agentFile()) + LF, Files.readString(settingsFile()));
            assertEquals(localRule + LF + EXCLUDE_RULE + LF, Files.readString(exclude));
        }
    }

    /** 损坏或不支持的索引不能被当成未跟踪，设置和排除文件都不创建。 */
    @Test
    void keepsSettingsWhenGitIndexCannotBeRead() throws IOException {
        project("");
        Files.writeString(root.resolve(GIT_INDEX), "DIRC");
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertSettingsWriteWarning(result);
        assertTrue(result.getOutput().contains("可能已受 Git 版本控制"), result.getOutput());
        assertFalse(Files.exists(settingsFile()));
        assertFalse(Files.exists(root.resolve(GIT_EXCLUDE)));
    }

    /** 即使设置已是所需内容，未跟踪时也会补排除规则，且不改设置时间戳。 */
    @Test
    void addsGitExcludeWhenSettingsAlreadyMatch() throws Exception {
        project("");
        String original = JAVA_HEADER + newArgumentLine(agentFile()) + LF;
        writeSettings(original);
        writeIndex(root, List.of());
        Path settings = settingsFile();
        Files.setLastModifiedTime(settings, FileTime.from(Instant.EPOCH.plusSeconds(1_000_000_000L)));
        var modified = Files.getLastModifiedTime(settings);
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertFalse(result.getOutput().contains(SETTINGS_WRITTEN), result.getOutput());
        assertEquals(original, Files.readString(settings));
        assertEquals(modified, Files.getLastModifiedTime(settings));
        assertEquals(EXCLUDE_RULE + LF, Files.readString(root.resolve(GIT_EXCLUDE)));
    }

    /** 缺少根项目的仓库时只提示，根目录之外的跟踪记录和排除文件都不会被使用。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void searchesNoHigherThanGradleRoot(boolean parentRepository) throws Exception {
        Path parent = root;
        String original = "外层本地规则" + LF;
        Path outerExclude = parent.resolve(GIT_EXCLUDE);
        if (parentRepository) {
            Files.createDirectories(outerExclude.getParent());
            Files.writeString(outerExclude, original);
            writeIndex(parent, List.of(NESTED_PROJECT + "/" + SETTINGS_PATH));
        }
        root = Files.createDirectories(parent.resolve(NESTED_PROJECT));
        project("", false);
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertTrue(result.getOutput().contains(NO_REPOSITORY), result.getOutput());
        assertEquals(JAVA_HEADER + newArgumentLine(agentFile()) + LF, Files.readString(settingsFile()));
        assertFalse(Files.exists(root.resolve(GIT_ENTRY)));
        if (parentRepository) {
            assertEquals(original, Files.readString(outerExclude));
        }
    }

    /** 目录链接指向根项目外时，外部设置和本地排除文件都保持原样。 */
    @Test
    void refusesSettingsDirectoryLinkedOutsideProject() throws IOException {
        Path outside = Files.createDirectory(root.resolve("outside"));
        root = Files.createDirectory(root.resolve(NESTED_PROJECT));
        Path externalSettings = outside.resolve(settingsFile().getFileName());
        String original = JAVA_HEADER + JAVA_SETTING;
        Files.writeString(externalSettings, original);
        project("");
        linkSettingsDirectory(outside);
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertSettingsWriteWarning(result);
        assertTrue(result.getOutput().contains(OUTSIDE_ROOT), result.getOutput());
        assertEquals(original, Files.readString(externalSettings));
        assertFalse(Files.exists(root.resolve(GIT_EXCLUDE)));
    }

    /** 链接留在根项目内也应检查实际对应的索引条目。 */
    @Test
    void protectsTrackedTargetOfInternalSettingsLink() throws Exception {
        project("");
        String directory = "local-settings";
        Path target = Files.createDirectory(root.resolve(directory)).resolve(settingsFile().getFileName());
        String original = JAVA_HEADER + JAVA_SETTING;
        Files.writeString(target, original);
        linkSettingsDirectory(target.getParent());
        writeIndex(root, List.of(directory + "/" + target.getFileName()));
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertSettingsWriteWarning(result);
        assertTrue(result.getOutput().contains("已受 Git 版本控制"), result.getOutput());
        assertEquals(original, Files.readString(target));
        assertFalse(Files.exists(root.resolve(GIT_EXCLUDE)));
    }

    /** 具有 POSIX 权限的文件系统会保留两种现有权限，新建时采用 0644。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesPosixModeForBothTextFiles(boolean existing) throws IOException {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView(PosixFileAttributeView.class),
                "当前文件系统不支持 POSIX 文件权限");
        project("");
        var settings = settingsFile();
        var exclude = root.resolve(GIT_EXCLUDE);
        String defaultMode = "rw-r--r--";
        var settingsMode = PosixFilePermissions.fromString(existing ? "rw-rw-r--" : defaultMode);
        var excludeMode = PosixFilePermissions.fromString(existing ? "rw-------" : defaultMode);
        if (existing) {
            writeSettings(JAVA_HEADER + JAVA_SETTING);
            Files.writeString(exclude, "# 本地规则" + LF);
            Files.setPosixFilePermissions(settings, settingsMode);
            Files.setPosixFilePermissions(exclude, excludeMode);
        }
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertTrue(result.getOutput().contains(SETTINGS_WRITTEN), result.getOutput());
        assertEquals(settingsMode, Files.getPosixFilePermissions(settings));
        assertEquals(excludeMode, Files.getPosixFilePermissions(exclude));
        assertTrue(Files.readString(exclude).endsWith(EXCLUDE_RULE + LF));
    }

    /** 工作树的 .git 文件保持原样，不写入其指向的元数据。 */
    @Test
    void skipsGitWorktreePointer() throws IOException {
        project("", false);
        var git = root.resolve(GIT_ENTRY);
        String pointer = "gitdir: ./other-metadata\n";
        Files.writeString(git, pointer);
        var result = run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED);
        assertTrue(result.getOutput().contains("跳过 Git 本地排除规则"), result.getOutput());
        assertEquals(pointer, Files.readString(git));
        assertFalse(Files.exists(root.resolve("other-metadata")));
        assertEquals(JAVA_HEADER + newArgumentLine(agentFile()) + LF, Files.readString(settingsFile()));
    }

    /** Windows 独占和禁止删除的情况都应告警，原文件和目录内容保持不变。 */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void keepsSettingsWhenWindowsFileIsInUse() throws IOException {
        project("");
        String original = JAVA_HEADER + JAVA_SETTING;
        writeSettings(original);
        try (var ignored = FileChannel.open(settingsFile(), StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_READ,
                ExtendedOpenOption.NOSHARE_WRITE, ExtendedOpenOption.NOSHARE_DELETE)) {
            assertSettingsWriteWarning(run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED));
        }
        assertUnchangedSettings(original);
        // 可以读取但不能替换，覆盖创建暂存文件后原子移动失败的清理路径。
        try (var ignored = FileChannel.open(settingsFile(), StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE)) {
            assertSettingsWriteWarning(run(CONFIGURE_IDEA, OPEN_IDEA_ENABLED));
        }
        assertUnchangedSettings(original);
    }

    /** 将父构建已解析的官方 Lombok 提供给完全离线的 TestKit 构建。 */
    @BeforeAll
    static void prepareRepository() throws IOException {
        String version = Projection.TESTED_LOMBOK_VERSION;
        var artifact = Files.createDirectories(FIXTURE_REPOSITORY.resolve("org/projectlombok/lombok/" + version));
        var destination = artifact.resolve(OFFICIAL_JAR.getFileName());
        if (Files.notExists(destination)) {
            Files.copy(OFFICIAL_JAR, destination);
        }
        assertEquals(-1L, Files.mismatch(OFFICIAL_JAR, destination), "离线夹具应使用实际解析的 Lombok");
        Files.writeString(artifact.resolve("lombok-" + version + ".pom"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>org.projectlombok</groupId>
                  <artifactId>lombok</artifactId>
                  <version>%s</version>
                </project>
                """.formatted(version));
    }

    /** 用真实 JAR 应用插件，消费构建仅配置工具链与本用例特有的脚本。 */
    private void project(String extraBuildScript) throws IOException {
        project(extraBuildScript, true);
    }

    /** 默认创建私有 Git 元数据，测试无仓库或工作树时由用例显式提供替代场景。 */
    private void project(String extraBuildScript, boolean gitDirectory) throws IOException {
        if (gitDirectory) {
            Files.createDirectories(root.resolve(GIT_INFO));
        }
        Files.writeString(root.resolve(SETTINGS_SCRIPT), """
                rootProject.name = 'lombokplus-consumer'
                dependencyResolutionManagement {
                    repositories { maven { url = uri('%s') } }
                }
                """.formatted(FIXTURE_REPOSITORY.toUri().toASCIIString()));
        consumerScript(root, extraBuildScript);
    }

    /** 为根项目或子项目生成实际加载待测插件的构建脚本。 */
    private static void consumerScript(Path project, String extraBuildScript) throws IOException {
        Files.writeString(project.resolve(BUILD_SCRIPT), """
                buildscript {
                    dependencies {
                        classpath files(providers.gradleProperty('%s').get())
                        def original = providers.gradleProperty('%s').orNull
                        if (original != null) classpath files(original)
                    }
                }
                apply plugin: 'java'
                apply plugin: '%s'
                java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }
                """.formatted(TEST_JAR_PROPERTY, ORIGINAL_JAR_PROPERTY, PLUGIN_ID) + extraBuildScript);
    }

    /** 写一个必须由处理器生成工厂、访问器和别名才能编译成功的 record。 */
    private void projection(String sourceSet, String className) throws IOException {
        var folder = Files.createDirectories(root.resolve("src").resolve(sourceSet).resolve("java/example"));
        Files.writeString(folder.resolve(className + ".java"), """
                package example;
                import io.github.icodejoo.lombokplus.Pick;

                @Pick(from = %1$s.Origin.class, fields = {"id:userId", "name"})
                public record %1$s() {
                    record Origin(long id, String name) {}

                    public static void main(String[] args) {
                        var projection = %1$s.from(new Origin(42, "Ada"));
                        if (projection.userId() != 42 || !projection.name().equals("Ada")) {
                            throw new AssertionError(projection);
                        }
                        System.out.println("Projection OK: " + projection.userId() + " " + projection.name());
                    }
                }
                """.formatted(className));
    }

    /** 添加运行已编译投影样例的任务，从实际值检查生成工厂。 */
    private static String runProjection(String sourceSet, String className) {
        return """
                tasks.register('%s', JavaExec) {
                    classpath = sourceSets.%s.runtimeClasspath
                    mainClass = 'example.%s'
                }
                """.formatted(VERIFY_PROJECTION, sourceSet, className);
    }

    /** 每个 TestKit 调用都离线且显式传入临时代理路径。 */
    private BuildResult run(String... tasks) {
        return runner(MODULE_JAR, tasks).build();
    }

    /** 在同样隔离的工程里捕获预期的真实 Gradle 失败。 */
    private BuildResult runAndFail(String... tasks) {
        return runner(MODULE_JAR, tasks).buildAndFail();
    }

    /** 允许从夹具 JAR 启动，同时始终把安装目标限制在临时工程下。 */
    private GradleRunner runner(Path jar, String... tasks) {
        var arguments = new ArrayList<>(List.of("--offline", "--console=plain", "--stacktrace",
                "-P" + TEST_JAR_PROPERTY + "=" + jar, "-Plombokplus.agentFile=" + agentFile()));
        arguments.addAll(Arrays.asList(tasks));
        return GradleRunner.create()
                .withTestKitDir(TEST_KIT_HOME.toFile())
                .withProjectDir(root.toFile())
                .withArguments(arguments);
    }

    /** 指向该用例独有的代理地址。 */
    private Path agentFile() {
        return root.resolve("agent").resolve(AGENT_FILENAME);
    }

    /** 指向临时工程中的设置文件。 */
    private Path settingsFile() {
        return root.resolve(SETTINGS_PATH);
    }

    /** 写入指定原始字符串，供测试逐字节比较编辑结果。 */
    private void writeSettings(String text) throws IOException {
        var settings = settingsFile();
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, text);
    }

    /** 仅在平台允许创建目录符号链接时运行链接夹具。 */
    private void linkSettingsDirectory(Path target) throws IOException {
        try {
            Files.createSymbolicLink(settingsFile().getParent(), target);
        } catch (IOException | UnsupportedOperationException failure) {
            assumeTrue(false, "当前系统不允许创建目录符号链接：" + failure.getMessage());
        }
    }

    /** 按 OpenIDEA 的要求组装一条带默认参数的配置。 */
    private static String newArgumentLine(Path agent, Path... sources) {
        return VM_ASSIGNMENT + "\"" + DEFAULT_VM_ARGUMENTS + " " + pluginArguments(agent, sources) + "\"";
    }

    /** 将夹具路径换算为独立预期的 JVM 参数。 */
    private static String pluginArguments(Path agent, Path... sources) {
        var paths = Arrays.stream(sources).map(GradlePluginIntegrationTest::argumentPath).toList();
        return AGENT_ARGUMENT + argumentPath(agent) + " " + ROOTS_ARGUMENT
                + String.join(File.pathSeparator, paths);
    }

    /** 预期参数中的本地绝对路径使用正斜杠。 */
    private static String argumentPath(Path path) {
        return path.toAbsolutePath().toString().replace(File.separatorChar, '/');
    }

    /** 确认 Gradle 成功执行任务，并输出明确的文件写入诊断。 */
    private static void assertSettingsWriteWarning(BuildResult result) {
        assertEquals(TaskOutcome.SUCCESS, result.task(":" + CONFIGURE_IDEA).getOutcome(), result.getOutput());
        assertTrue(result.getOutput().contains(SETTINGS_WARNING), result.getOutput());
    }

    /** 校验设置和目录里原有的文件都保持不变。 */
    private void assertUnchangedSettings(String original) throws IOException {
        var settings = settingsFile();
        assertArrayEquals(original.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(settings));
        try (var files = Files.list(settings.getParent())) {
            assertEquals(List.of(settings), files.toList());
        }
    }

    /** 构造 SHA-1 Git 仓库的 v2 索引，包含完整头部、条目、路径边界、对齐和校验和。 */
    private static void writeIndex(Path repository, List<String> paths) throws Exception {
        var data = new ByteArrayOutputStream();
        var hash = MessageDigest.getInstance("SHA-1");
        try (var output = new DataOutputStream(data)) {
            output.writeBytes("DIRC");
            output.writeInt(2);
            output.writeInt(paths.size());
            for (String path : paths.stream().sorted().toList()) {
                int entryStart = data.size();
                byte[] relative = path.getBytes(StandardCharsets.UTF_8);
                output.write(new byte[24]); // ctime、mtime、设备和 inode。
                output.writeInt(0100644);
                output.write(new byte[12]); // uid、gid 和文件长度。
                output.write(hash.digest(relative));
                output.writeShort(relative.length);
                output.write(relative);
                output.writeByte(0);
                while ((data.size() - entryStart) % Long.BYTES != 0) {
                    output.writeByte(0);
                }
            }
            output.write(hash.digest(data.toByteArray()));
        }
        Files.write(repository.resolve(GIT_INDEX), data.toByteArray());
    }

    /** 核对代理完整保留官方启动入口，按顺序合并 ECJ SPI，并排除 Gradle 文件。 */
    private static void assertAgent(Path file) throws IOException {
        try (var agent = new JarFile(file.toFile());
                var official = new JarFile(OFFICIAL_JAR.toFile());
                var module = new JarFile(MODULE_JAR.toFile())) {
            Manifest manifest = agent.getManifest();
            assertNotNull(manifest);
            assertEquals("lombok.launch.Agent", manifest.getMainAttributes().getValue("Premain-Class"));
            assertNotNull(agent.getEntry(LOMBOK_AGENT_CLASS));
            assertNotNull(agent.getEntry("io/github/icodejoo/lombokplus/EclipseProjection.class"));
            assertNotNull(agent.getEntry("META-INF/ShadowClassLoader"));
            assertEquals(spi(official) + "\n" + spi(module), spi(agent));
            assertTrue(agent.stream().map(ZipEntry::getName).noneMatch(name ->
                    name.startsWith("io/github/icodejoo/lombokplus/gradle/") || name.startsWith("META-INF/gradle-plugins/")));
        }
    }

    /** 读取 SPI 以检查官方条目和扩展条目的精确顺序。 */
    private static String spi(JarFile jar) throws IOException {
        assertNotNull(jar.getEntry(ECLIPSE_SPI), jar.getName());
        try (var input = jar.getInputStream(jar.getEntry(ECLIPSE_SPI))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 检查生成、重复运行和占用后的代理目录都没有暂存文件。 */
    private void assertNoStagingFiles() throws IOException {
        try (var files = Files.list(agentFile().getParent())) {
            assertEquals(List.of(agentFile()), files.toList());
        }
    }
}
