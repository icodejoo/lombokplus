package io.github.icodejoo.lombokplus.gradle;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 从插件 JAR 读取用法指引并且只维护 Gradle 根项目的 AGENTS.md。 */
@DisableCachingByDefault(because = "AGENTS.md 可由用户随时编辑，不能由缓存覆盖")
public abstract class GenerateAgentsGuide extends DefaultTask {
    /** 根目录中唯一允许更新的文件名。 */
    private static final String GUIDE_FILE = "AGENTS.md";
    /** 插件 JAR 内指引模板的共同路径前缀。 */
    private static final String RESOURCE_PREFIX = InstallEditorAgent.GRADLE_PACKAGE + "agents-guide-";
    /** 静态模板中只替换此版本占位符。 */
    private static final String VERSION_TOKEN = "@VERSION@";
    /** 版本行只允许使用普通制品版本字符。 */
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]*");
    /** 新文件使用普通文档权限，已有文件沿用原权限。 */
    private static final String NEW_FILE_PERMISSIONS = "rw-r--r--";
    /** 已有文件不可写时保留原文件并提示检查属性。 */
    private static final String READ_ONLY = "AGENTS.md 不可写，请检查权限或只读属性。";
    /** 略过不宜自动修改的文件时使用的日志格式。 */
    private static final String PRESERVED = "未修改 {}。{}";
    /** Windows 文件共享错误需要探测，不能依赖操作系统的本地化文案。 */
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    /** 创建供 Gradle 管理的指引任务。 */
    public GenerateAgentsGuide() {}

    /**
     * 返回指引所在的根目录属性。
     * @return Gradle 根项目目录
     */
    @Internal
    public abstract DirectoryProperty getRootDirectory();

    /**
     * 返回指引和版本的制品属性。
     * @return lombokplus 自身的 JAR
     */
    @Internal
    public abstract RegularFileProperty getPluginJar();

    /**
     * 返回已解析的指引语言属性。
     * @return zh 或 en
     */
    @Internal
    public abstract Property<String> getLanguage();

    /**
     * 返回生成开关。
     * @return 启用时为 true
     */
    @Internal
    public abstract Property<Boolean> getGenerate();

    /**
     * 返回失败是否降级的属性。
     * @return IDE 同步时为 true
     */
    @Internal
    public abstract Property<Boolean> getLenient();

    /** 为显式任务和同步任务冻结执行参数。 */
    void configure(Directory root, File jar, String language, boolean lenient, boolean generate) {
        setGroup("documentation");
        setDescription("生成或更新 Gradle 根项目的 lombokplus 智能体指引");
        getRootDirectory().set(root);
        getRootDirectory().disallowChanges();
        getPluginJar().fileValue(jar);
        getLanguage().set(language);
        getLenient().set(lenient);
        getGenerate().set(generate);
        doNotTrackState("指引文件可能随时被用户编辑，任务只在内容变化时写入");
    }

    /** 比较受管区块后原子更新指引，按任务模式处理意外失败。 */
    @TaskAction
    public void generate() {
        if (!getGenerate().get()) {
            getLogger().lifecycle("AGENTS.md 生成已关闭，可用 -P{}=true 开启，或将 {} 设为 true。",
                    LombokPlusPlugin.AGENTS_PROPERTY, LombokPlusPlugin.AGENTS_TASK);
            return;
        }
        Path target = getRootDirectory().get().getAsFile().toPath().resolve(GUIDE_FILE);
        try {
            // 先定位根项目的真实目录，之后的暂存和替换都在该目录内完成。
            target = target.getParent().toRealPath().resolve(GUIDE_FILE);
            String original = readExisting(target);
            String guide = loadGuide();
            AgentsGuide.Edit edit;
            try {
                edit = AgentsGuide.edit(original, guide, LombokPlusPlugin.ENGLISH_GUIDE_LANGUAGE.equals(getLanguage().get()));
            } catch (IllegalArgumentException malformed) {
                getLogger().warn(PRESERVED, target, malformed.getMessage());
                return;
            }
            if (!edit.text().equals(original) && replace(target, original, edit.text())) {
                getLogger().lifecycle(edit.appended() ? "已在 AGENTS.md 末尾追加 lombokplus 指引区块。"
                        : "已写入 AGENTS.md 的 lombokplus 指引区块。");
            }
        } catch (PreserveFile failure) {
            getLogger().warn(PRESERVED, target, failure.getMessage());
        } catch (IOException | RuntimeException failure) {
            String message = "未能生成 " + target + "。请处理后重试：" + failure.getMessage();
            if (!getLenient().get()) {
                throw new GradleException(message, failure);
            }
            getLogger().warn(message);
            getLogger().info("AGENTS.md 生成失败详情", failure);
        }
    }

    /** 从同一制品读取静态 UTF-8 正文和版本，只在正文中替换版本标记。 */
    private String loadGuide() throws IOException {
        try (var jar = new JarFile(getPluginJar().get().getAsFile())) {
            var manifest = jar.getManifest();
            String version = manifest == null ? null
                    : manifest.getMainAttributes().getValue(Attributes.Name.IMPLEMENTATION_VERSION);
            if (version == null || !VERSION.matcher(version).matches()) {
                throw new IOException("插件 JAR 缺少有效的 Implementation-Version");
            }
            var entry = jar.getJarEntry(RESOURCE_PREFIX + getLanguage().get() + ".md");
            if (entry == null) {
                throw new IOException("插件 JAR 缺少指引模板");
            }
            try (var input = jar.getInputStream(entry)) {
                return new String(input.readAllBytes(), StandardCharsets.UTF_8).stripTrailing()
                        .replace(VERSION_TOKEN, version);
            }
        }
    }

    /** 读取普通文件的 UTF-8 内容，不跟随链接，也不把读失败误当作文件不存在。 */
    private static String readExisting(Path target) throws IOException {
        try {
            var attributes = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink()) {
                throw new PreserveFile("AGENTS.md 是符号链接，请手工处理。");
            }
            if (!attributes.isRegularFile()) {
                throw new IOException("AGENTS.md 路径不是普通文件");
            }
            try (var input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                // 拒绝破损的 UTF-8，防止解码替换字符改动用户区块。
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(input.readAllBytes())).toString();
            } catch (CharacterCodingException failure) {
                throw new PreserveFile("文件不是有效的 UTF-8，已跳过。");
            } catch (AccessDeniedException failure) {
                throw new PreserveFile("AGENTS.md 不可读写，请检查权限。");
            }
        } catch (NoSuchFileException missing) {
            return null;
        } catch (FileSystemException failure) {
            throw checkOccupied(target, failure);
        }
    }

    /** 同目录暂存并原子替换，已有文件不可写或被改动时保留它。 */
    private static boolean replace(Path target, String original, String updated) throws IOException {
        if (original != null && !Files.isWritable(target)) {
            throw new PreserveFile(READ_ONLY);
        }
        Path directory = target.getParent();
        // 暂存文件创建失败属于目录等写入错误，交由严格或宽松任务处理。
        Path staging = Files.createTempFile(directory, ".lombokplus-agents-", ".tmp");
        try {
            Files.writeString(staging, updated);
            String current = readExisting(target);
            if (updated.equals(current)) {
                return false;
            }
            if (!Objects.equals(original, current)) {
                throw new PreserveFile("AGENTS.md 在读取后已被修改，请重试。");
            }
            if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null) {
                var permissions = original == null ? PosixFilePermissions.fromString(NEW_FILE_PERMISSIONS)
                        : Files.getPosixFilePermissions(target, LinkOption.NOFOLLOW_LINKS);
                Files.setPosixFilePermissions(staging, permissions);
            }
            try {
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (FileSystemException failure) {
                if (original != null && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isWritable(target)) {
                    throw new PreserveFile(READ_ONLY);
                }
                throw checkOccupied(target, failure);
            }
            return true;
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    /** 沿用代理的 Windows 独占探测，仅将目标文件的共享冲突降级。 */
    private static IOException checkOccupied(Path target, FileSystemException failure) throws IOException {
        if (WINDOWS && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            try {
                InstallEditorAgent.checkWindowsSharing(target);
            } catch (FileSystemException occupied) {
                if (!(occupied instanceof AccessDeniedException) && occupied.getClass() == FileSystemException.class) {
                    return new PreserveFile("AGENTS.md 正被占用，请关闭占用文件的程序后重试。");
                }
            }
        }
        return failure;
    }

    /** 表示应保留用户文件并告警的预期情况。 */
    private static final class PreserveFile extends IOException {
        /** Java 序列化版本。 */
        private static final long serialVersionUID = 1L;

        /** 用可操作的中文原因说明应如何手工处理。 */
        private PreserveFile(String reason) {
            super(reason);
        }
    }
}
