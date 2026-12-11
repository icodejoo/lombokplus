package io.github.icodejoo.lombokplus.gradle;

import com.sun.nio.file.ExtendedOpenOption;
import java.io.BufferedOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 生成 jdtls 能通过 -javaagent 加载的官方 Lombok 与扩展合并包。 */
@DisableCachingByDefault(because = "代理安装需检测用户目录中的现有文件和文件占用")
public abstract class InstallEditorAgent extends DefaultTask {
    /** jdtls 使用的 Eclipse handler 服务清单。 */
    private static final String ECLIPSE_SPI = "META-INF/services/lombok.eclipse.EclipseAnnotationHandler";
    /** 让 Lombok 的 ShadowClassLoader 发现扩展的标记。 */
    private static final String SHADOW_MARKER = "META-INF/ShadowClassLoader";
    /** 扩展中可供编译器加载的包路径。 */
    static final String EXTENSION_PACKAGE = "io/github/icodejoo/lombokplus/";
    /** 代理不携带 Gradle 插件实现。 */
    static final String GRADLE_PACKAGE = EXTENSION_PACKAGE + "gradle/";
    /** 已有代理必须包含的 Lombok 启动类。 */
    private static final String LOMBOK_AGENT_CLASS = "lombok/launch/Agent.class";
    /** 未安装代理时的统一任务诊断。 */
    private static final String INSTALL_FAILURE = "未安装 LombokPlus 编辑器代理";
    /** Windows 文件共享限制的提示。 */
    private static final String OCCUPIED = "代理文件正被 Java 语言服务占用，请先停止它再运行 "
            + LombokPlusPlugin.INSTALL_TASK;

    /** 创建供 Gradle 管理的安装任务。 */
    public InstallEditorAgent() {
        getLenient().convention(false);
    }

    /**
     * 指定作为代理基础的官方 Lombok。
     * @return 解析到的 Lombok JAR，离线缺失时为空
     */
    @Internal
    public abstract RegularFileProperty getOfficialLombok();

    /**
     * 指定提供注解、handler 和 SPI 的 lombokplus。
     * @return 插件自身的 JAR
     */
    @Internal
    public abstract RegularFileProperty getExtensionJar();

    /**
     * 指定 jdtls 从全局设置加载的文件。
     * @return 合并代理的输出位置
     */
    // 任务不跟踪文件状态，避免 Gradle 在执行前验证路径或创建输出目录。
    @Internal
    public abstract RegularFileProperty getAgentFile();

    /**
     * 指定安装异常是否降级为告警。
     * @return IDE 同步任务为 true，手动安装任务为 false
     */
    @Input
    public abstract Property<Boolean> getLenient();

    /** 生成并安装代理，只有同步任务将一般安装异常降级为告警。 */
    @TaskAction
    public void install() {
        try {
            Path target = getAgentFile().get().getAsFile().toPath();
            checkAgentSuffix(target);
            var official = getOfficialLombok().getOrNull();
            if (official == null) {
                getLogger().lifecycle(INSTALL_FAILURE + "，无法解析官方 Lombok JAR。"
                        + "请检查项目仓库和 Lombok 依赖后再运行 {}", LombokPlusPlugin.INSTALL_TASK);
                return;
            }
            Files.createDirectories(target.getParent());
            Path staging = Files.createTempFile(target.getParent(), "lombokplus-agent-", ".tmp");
            try {
                merge(official.getAsFile().toPath(), getExtensionJar().get().getAsFile().toPath(), staging);
                if (replaceIfChanged(staging, target)) {
                    getLogger().lifecycle("已安装 LombokPlus 编辑器代理。首次需在 OpenIDEA 全局设置里添加 "
                            + OpenIdeaSettings.AGENT_ARGUMENT + "{}，并重启 Java 语言服务", target);
                }
            } finally {
                Files.deleteIfExists(staging);
            }
        } catch (IOException | RuntimeException failure) {
            String message = INSTALL_FAILURE + "。请处理以下问题后再运行 "
                    + LombokPlusPlugin.INSTALL_TASK + "：" + failure.getMessage();
            if (!getLenient().get()) {
                throw new GradleException(message, failure);
            }
            getLogger().warn(message);
            getLogger().info("编辑器代理安装失败详情", failure);
        }
    }

    /** 先比较完整内容，再在同一目录原子替换，避免 jdtls 读到写了一半的 JAR。 */
    private boolean replaceIfChanged(Path staging, Path target) throws IOException {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        try {
            if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("拒绝覆盖已有路径，目标不是普通文件：" + target);
                }
                // jdtls 可共享读时，字节相同则直接返回，即使它仍阻止删除或写入。
                boolean unchanged = Files.mismatch(staging, target) == -1L;
                verifyExistingAgent(target);
                if (unchanged) {
                    return false;
                }
                if (windows) {
                    checkWindowsSharing(target);
                }
            }
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (FileSystemException | FileNotFoundException failure) {
            // 完全独占会让 mismatch 也失败，探测还能覆盖比较结束后才打开文件的竞争窗口。
            if (windows && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    checkWindowsSharing(target);
                } catch (FileSystemException occupied) {
                    if (occupied instanceof AccessDeniedException) {
                        throw failure;
                    }
                    getLogger().warn(OCCUPIED);
                    return false;
                }
            }
            throw failure;
        }
    }

    /** 检查用户提供的路径以 JAR 后缀结尾。 */
    static void checkAgentSuffix(Path target) throws IOException {
        if (target.getFileName() == null || !target.getFileName().toString().endsWith(LombokPlusPlugin.JAR_SUFFIX)) {
            throw new IOException("agentFile 必须以 " + LombokPlusPlugin.JAR_SUFFIX + " 结尾：" + target);
        }
    }

    /** 拒绝将非 ZIP 文件或不含 Lombok 启动入口的 ZIP 用作代理。 */
    static void verifyExistingAgent(Path target) throws IOException {
        String reason = "拒绝覆盖已有文件，目标不是 Lombok 代理 JAR：" + target;
        try (var archive = new ZipFile(target.toFile())) {
            var agent = archive.getEntry(LOMBOK_AGENT_CLASS);
            if (agent == null || agent.isDirectory()) {
                throw new IOException(reason);
            }
        } catch (ZipException invalidArchive) {
            throw new IOException(reason, invalidArchive);
        }
    }

    /** 尝试像替换文件一样独占现有文件，同时避免修改文件。 */
    static void checkWindowsSharing(Path target) throws IOException {
        try (var ignored = FileChannel.open(target, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_READ,
                ExtendedOpenOption.NOSHARE_WRITE, ExtendedOpenOption.NOSHARE_DELETE, LinkOption.NOFOLLOW_LINKS)) {
            // 只检查能否打开，立即归还句柄。
        }
    }

    /** 沿用官方 Lombok 的完整归档和 manifest，并按官方在前的顺序合并 ECJ SPI。 */
    private static void merge(Path official, Path extension, Path output) throws IOException {
        try (var base = new ZipFile(official.toFile()); var module = new ZipFile(extension.toFile())) {
            var extensionSpi = module.getEntry(ECLIPSE_SPI);
            if (base.getEntry(ECLIPSE_SPI) == null || extensionSpi == null || module.getEntry(SHADOW_MARKER) == null) {
                throw new IOException("Lombok 或 lombokplus JAR 缺少合并代理所需的 SPI 或 ShadowClassLoader 标记");
            }

            try (var merged = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(output)))) {
                var officialEntries = base.entries();
                while (officialEntries.hasMoreElements()) {
                    var entry = officialEntries.nextElement();
                    copyEntry(base, entry, merged);
                    if (ECLIPSE_SPI.equals(entry.getName())) {
                        merged.write('\n');
                        try (var input = module.getInputStream(extensionSpi)) {
                            input.transferTo(merged);
                        }
                    }
                    merged.closeEntry();
                }
                var extensionEntries = module.entries();
                while (extensionEntries.hasMoreElements()) {
                    var entry = extensionEntries.nextElement();
                    String name = entry.getName();
                    // 只复制扩展包和缺失的标记，Gradle 插件描述符也不会进入代理。
                    boolean ownClass = name.startsWith(EXTENSION_PACKAGE) && !name.startsWith(GRADLE_PACKAGE);
                    boolean missingMarker = SHADOW_MARKER.equals(name) && base.getEntry(SHADOW_MARKER) == null;
                    if (!entry.isDirectory() && (ownClass || missingMarker)) {
                        copyEntry(module, entry, merged);
                        merged.closeEntry();
                    }
                }
            }
        }
    }

    /** 将单个条目的时间和字节保留到输出流中，留给调用者按需追加 SPI。 */
    private static void copyEntry(ZipFile source, ZipEntry entry, ZipOutputStream merged) throws IOException {
        var copy = new ZipEntry(entry.getName());
        copy.setTime(entry.getTime());
        merged.putNextEntry(copy);
        try (var input = source.getInputStream(entry)) {
            input.transferTo(merged);
        }
    }
}
