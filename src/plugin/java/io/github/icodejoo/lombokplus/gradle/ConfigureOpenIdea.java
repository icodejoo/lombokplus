package io.github.icodejoo.lombokplus.gradle;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import java.util.regex.Pattern;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** 按工程的代理路径和源码根维护一项 OpenIDEA 本地设置。 */
@DisableCachingByDefault(because = "OpenIDEA 设置可由用户随时修改，不能由缓存覆盖")
public abstract class ConfigureOpenIdea extends DefaultTask {
    /** 设置文件相对于 Gradle 根项目目录的位置。 */
    private static final String SETTINGS_PATH = ".openidea/settings.toml";
    /** 在 OpenIDEA 设置目录内保护本机文件的忽略规则。 */
    private static final String LOCAL_IGNORE = ".gitignore";
    /** 匹配 JVM 参数里的空白，包括非 ASCII 空白。 */
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    /** Git 仓库的本地元数据入口。 */
    private static final String GIT_ENTRY = ".git";
    /** Git 的本机排除规则文件。 */
    private static final String GIT_EXCLUDE = "info/exclude";
    /** Git 索引记录当前受版本控制的路径。 */
    private static final String GIT_INDEX = "index";
    /** HEAD 指出当前检出的分支或提交。 */
    private static final String GIT_HEAD = "HEAD";
    /** 松散引用所在的 Git 元数据目录。 */
    private static final String GIT_REFS = "refs";
    /** 松散引用目录中保存本地分支的子目录。 */
    private static final String GIT_HEADS = "heads";
    /** Git 引用固定使用正斜杠分隔各段。 */
    private static final String REF_SEPARATOR = "/";
    /** 引用名开头和末尾需要检查的点号。 */
    private static final String REF_DOT = ".";
    /** 本地分支引用的完整前缀。 */
    private static final String BRANCH_REF_PREFIX = GIT_REFS + REF_SEPARATOR + GIT_HEADS + REF_SEPARATOR;
    /** 指向本地分支的符号 HEAD 前缀。 */
    private static final String SYMBOLIC_HEAD_PREFIX = "ref: " + BRANCH_REF_PREFIX;
    /** Git 将已打包的引用集中保存在这个文件中。 */
    private static final String GIT_PACKED_REFS = "packed-refs";
    /** Git 引用中不允许出现的控制字符、空格和路径特殊字符。 */
    private static final Pattern INVALID_REF_CHARACTER = Pattern.compile("[\\p{Cntrl} ~^:?*\\[\\\\]");
    /** 打包引用条目包含 SHA-1 或 SHA-256 对象名，以及一个完整引用名。 */
    private static final Pattern PACKED_REF_ENTRY = Pattern.compile("[0-9a-fA-F]{40}(?:[0-9a-fA-F]{24})?[ \\t]+(\\S+)");
    /** 新文本文件使用 0644，避免暂存文件的默认权限随原子替换保留下来。 */
    private static final String NEW_FILE_PERMISSIONS = "rw-r--r--";
    /** Git 排除文件中的规则按行书写。 */
    private static final String LF = "\n";
    /** 已有本地排除文件可能采用 Windows 行尾。 */
    private static final String CRLF = "\r\n";
    /** 自带的忽略文件只在首次写入时创建。 */
    private static final String IGNORE_TEXT = "# 本目录是 lombokplus 生成的本机文件，不应提交" + LF + "*" + LF;
    /** 用户可以显式开启设置写入的两种方式。 */
    private static final String OPT_IN = "可用 -P" + LombokPlusPlugin.OPEN_IDEA_PROPERTY
            + "=true 开启，或将 lombokplus 扩展的 writeOpenIdeaSettings 设为 true";

    /**
     * 保存已确认设置未跟踪的仓库及其判定结果。
     * @param directory 可维护本机排除规则的 Git 目录
     * @param unborn 索引缺失时是否已确认仓库尚无提交
     */
    private record UntrackedRepository(Path directory, boolean unborn) {}

    /** 表示有效开关以及是否由用户显式开启。 */
    enum WriteMode {
        /** 默认开启，仅在 Git 状态允许时写入。 */
        DEFAULT,
        /** 用户显式开启，接受 Git 状态无法确认的情况。 */
        ENABLED,
        /** 用户关闭或提供了无效的 Gradle 属性。 */
        DISABLED
    }

    /** 创建供 Gradle 管理的配置任务。 */
    public ConfigureOpenIdea() {}

    /**
     * 指定配置文件所在的工程目录。
     * @return Gradle 根项目目录
     */
    @Internal
    public abstract DirectoryProperty getProjectDirectory();

    /**
     * 指定任务是否写入设置。
     * @return 应用 Gradle 属性优先级后的开关
     */
    @Internal
    public abstract Property<WriteMode> getWriteSettings();

    /**
     * 指定配置中引用的代理。
     * @return 安装任务的输出位置
     */
    @Internal
    public abstract RegularFileProperty getAgentFile();

    /**
     * 指定写入参数时检查的 Java 源码根。
     * @return 按源码集排列的目录集合
     */
    @Internal
    public abstract ConfigurableFileCollection getSourceDirectories();

    /** 检查参数和文件后更新设置，遇到无法安全写入的情况时提示手动配置。 */
    @TaskAction
    public void configure() {
        WriteMode mode = getWriteSettings().get();
        if (mode == WriteMode.DISABLED) {
            getLogger().lifecycle("OpenIDEA 自动配置已关闭，{}。", OPT_IN);
            return;
        }
        Path project = getProjectDirectory().get().getAsFile().toPath().toAbsolutePath().normalize();
        Path settings = project.resolve(SETTINGS_PATH);
        Path agent = getAgentFile().get().getAsFile().toPath();
        var roots = getSourceDirectories().getFiles().stream().map(File::toPath).filter(Files::isDirectory)
                .map(ConfigureOpenIdea::argumentPath).distinct().toList();
        String agentPath = argumentPath(agent);
        String agentArgument = OpenIdeaSettings.AGENT_ARGUMENT + agentPath;
        String rootsArgument = OpenIdeaSettings.ROOTS_ARGUMENT + String.join(File.pathSeparator, roots);
        String defaultArgs = OpenIdeaSettings.DEFAULT_ARGUMENTS + " " + agentArgument + " " + rootsArgument;
        if (WHITESPACE.matcher(agentPath).find() || roots.stream().anyMatch(root -> WHITESPACE.matcher(root).find())) {
            warnManual(settings, "代理路径或源码根含空白字符，请为含空白的完整参数加引号", defaultArgs);
            return;
        }
        if (!Files.isRegularFile(agent)) {
            warnManual(settings, "未找到安装任务生成的代理，请先确认代理已安装", defaultArgs);
            return;
        }

        UntrackedRepository repository;
        boolean written = false;
        try {
            // 宽松安装失败后，已有的无关文件仍不可成为语言服务的 javaagent。
            InstallEditorAgent.checkAgentSuffix(agent);
            InstallEditorAgent.verifyExistingAgent(agent);
            Path realProject = project.toRealPath();
            Path directory = checkedDirectory(realProject, realProject.resolve(SETTINGS_PATH).getParent());
            Path target = directory.resolve(settings.getFileName());
            // 设置位于根项目，Git 查找也到这里为止。目录链接到项目内时同时检查实际目标。
            repository = untrackedRepository(realProject, target, mode);
            String original = readExisting(target);
            String updated = OpenIdeaSettings.edit(original, agentArgument, rootsArgument);
            if (!updated.equals(original)) {
                Files.createDirectories(directory);
                directory = checkedDirectory(realProject, directory);
                if (directory.equals(realProject)) {
                    throw new IOException("OpenIDEA 设置目录指向 Gradle 根目录，无法安全创建本机忽略规则");
                }
                createLocalIgnore(directory);
                written = replace(directory.resolve(settings.getFileName()), original, updated);
                if (written) {
                    getLogger().lifecycle("已写入 {}，更新 {} 中的代理和源码根参数。"
                            + "jdtls 已在运行时不会读取新参数，需要在 OpenIDEA 重启一次 Java 语言服务。",
                            settings, OpenIdeaSettings.ARGUMENT_KEY);
                }
            }
        } catch (IOException | IllegalArgumentException failure) {
            warnManual(settings, failure.getMessage(), defaultArgs);
            return;
        }
        if (repository == null) {
            return;
        }
        boolean excluded = false;
        try {
            excludeFromGit(project, repository.directory());
            excluded = true;
        } catch (IOException failure) {
            getLogger().warn("无法更新 Git 本地排除规则（{}），请手动排除 {}。", failure.getMessage(), settings);
        }
        if (repository.unborn() && written) {
            getLogger().lifecycle("Git 仓库尚无提交，settings.toml 当前未被跟踪{}。",
                    excluded ? "，已加入本机排除规则" : "");
        }
    }

    /** 将文件路径转成 JVM 参数所用的绝对路径和正斜杠。 */
    private static String argumentPath(Path path) {
        return path.toAbsolutePath().normalize().toString().replace(File.separatorChar, '/');
    }

    /** 说明放弃编辑的原因，并给出包含默认值的完整参数供用户手动设置。 */
    private void warnManual(Path settings, String reason, String args) {
        getLogger().warn("未修改 OpenIDEA 配置 {}（{}）。请手动设置 {}，已有自定义参数请保留。\n{}",
                settings, reason, OpenIdeaSettings.ARGUMENT_KEY, args);
    }

    /** 仅使用根项目的 Git 元数据，确认未跟踪后返回可维护排除规则的目录。 */
    private UntrackedRepository untrackedRepository(Path project, Path target, WriteMode mode) throws IOException {
        Path entry = project.resolve(GIT_ENTRY);
        if (Files.notExists(entry, LinkOption.NOFOLLOW_LINKS)) {
            getLogger().lifecycle("未找到 Git 仓库，跳过本地排除规则。");
            return null;
        }
        if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
            return unconfirmedRepository(mode, entry + " 不是可读的目录（例如工作树或子模块）");
        }
        Path git = checkedDirectory(project, entry);
        Path index = git.resolve(GIT_INDEX);
        String actual = project.relativize(target).toString().replace(File.separatorChar, '/');
        try {
            if (GitIndex.tracks(index, SETTINGS_PATH, actual)) {
                throw new IllegalArgumentException("该文件已受 Git 版本控制，写入本机路径会污染仓库");
            }
        } catch (NoSuchFileException missing) {
            // 确认实际元数据仍在 .git 内，并复核检查分支期间没有生成索引。
            if (git.equals(entry) && isUnbornRepository(git) && Files.notExists(index, LinkOption.NOFOLLOW_LINKS)) {
                return new UntrackedRepository(git, true);
            }
            return unconfirmedRepository(mode, "未找到 Git 索引");
        } catch (IOException failure) {
            return unconfirmedRepository(mode, failure.getMessage());
        }
        return new UntrackedRepository(git, false);
    }

    /** 只在符号 HEAD 有效且没有任何本地分支引用时确认仓库尚无提交。 */
    private static boolean isUnbornRepository(Path git) {
        try {
            String head = readGitMetadata(git.resolve(GIT_HEAD)).stripTrailing();
            if (!head.startsWith(SYMBOLIC_HEAD_PREFIX)
                    || !isValidBranchName(head.substring(SYMBOLIC_HEAD_PREFIX.length()))) {
                return false;
            }
            // 整棵松散分支目录和全部打包引用均无分支，才足以证明 HEAD 指向的分支也不存在。
            // 不需要将 HEAD 提供的分支名拼到文件系统路径中。
            return hasNoLooseBranches(git) && hasNoPackedBranches(git.resolve(GIT_PACKED_REFS));
        } catch (IOException | DirectoryIteratorException | SecurityException failure) {
            return false;
        }
    }

    /** 校验分支名原文，允许多级分支，拒绝路径跳转及其他不合法的 Git 引用形式。 */
    private static boolean isValidBranchName(String branch) {
        if (branch.contains("..") || branch.contains("@{") || branch.endsWith(REF_DOT)
                || INVALID_REF_CHARACTER.matcher(branch).find()) {
            return false;
        }
        for (String component : branch.split(REF_SEPARATOR, -1)) {
            if (component.isEmpty() || component.startsWith(REF_DOT) || component.endsWith(".lock")) {
                return false;
            }
        }
        return true;
    }

    /** 逐级确认松散引用目录的位置，再检查所有本地分支。 */
    private static boolean hasNoLooseBranches(Path git) throws IOException {
        Path refs = git.resolve(GIT_REFS);
        if (Files.notExists(refs, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        if (!isRealDirectory(refs)) {
            return false;
        }
        Path heads = refs.resolve(GIT_HEADS);
        return Files.notExists(heads, LinkOption.NOFOLLOW_LINKS) || containsOnlyDirectories(heads);
    }

    /** 递归扫描分支目录，遇到文件、链接或异常条目时停止确认。 */
    private static boolean containsOnlyDirectories(Path directory) throws IOException {
        if (!isRealDirectory(directory)) {
            return false;
        }
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                if (!containsOnlyDirectories(entry)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 拒绝符号链接和 Windows 目录联接，避免枚举引用目录之外的条目。 */
    private static boolean isRealDirectory(Path directory) throws IOException {
        return Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) && directory.toRealPath().equals(directory);
    }

    /** 忽略注释和剥离行，只接受没有本地分支引用的有效打包引用。 */
    private static boolean hasNoPackedBranches(Path packedRefs) throws IOException {
        if (Files.notExists(packedRefs, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        return readGitMetadata(packedRefs).lines().allMatch(line -> {
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("^")) {
                return true;
            }
            var entry = PACKED_REF_ENTRY.matcher(line);
            return entry.matches() && !entry.group(1).startsWith(BRANCH_REF_PREFIX);
        });
    }

    /** 只读打开普通元数据文件，链接或无法解码的内容不能用于确认仓库状态。 */
    private static String readGitMetadata(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Git 元数据不是普通文件：" + file);
        }
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(input.readAllBytes())).toString();
        }
    }

    /** Git 状态不明时，仅按显式开启的请求继续，且不碰仓库元数据。 */
    private UntrackedRepository unconfirmedRepository(WriteMode mode, String reason) throws IOException {
        String warning = reason + "，无法确认 settings.toml 是否已被版本控制。该文件可能已受 Git 版本控制，写入会带入本机路径";
        if (mode == WriteMode.DEFAULT) {
            throw new IOException(warning + "。如要强制写入，" + OPT_IN);
        }
        getLogger().lifecycle("跳过 Git 本地排除规则，{}。已显式开启 OpenIDEA 配置写入。", warning);
        return null;
    }

    /** 在写入本机路径前创建目录内的忽略规则，已有文件由用户维护。 */
    private static void createLocalIgnore(Path directory) throws IOException {
        try {
            Files.writeString(directory.resolve(LOCAL_IGNORE), IGNORE_TEXT,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (FileAlreadyExistsException existing) {
            // CREATE_NEW 保证即使其他进程抢先创建，也不会覆盖它的规则。
        }
    }

    /** 保留已有行尾风格，只补一条以仓库根为锚点的排除规则。 */
    private static void excludeFromGit(Path project, Path git) throws IOException {
        String rule = "/" + SETTINGS_PATH;
        Path exclude = git.resolve(GIT_EXCLUDE);
        Path directory = checkedDirectory(project, exclude.getParent());
        exclude = directory.resolve(exclude.getFileName());
        String original = readExisting(exclude);
        if (original != null && original.lines().anyMatch(rule::equals)) {
            return;
        }
        String newline = original != null && original.contains(CRLF) ? CRLF : LF;
        String prefix = original == null ? "" : original;
        if (!prefix.isEmpty() && !prefix.endsWith(LF)) {
            prefix += newline;
        }
        Files.createDirectories(directory);
        directory = checkedDirectory(project, directory);
        replace(directory.resolve(exclude.getFileName()), original, prefix + rule + newline);
    }

    /** 现有目录解析到真实位置，拒绝指向项目目录外的符号链接或 Windows 联接。 */
    private static Path checkedDirectory(Path project, Path directory) throws IOException {
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return directory;
        }
        Path real = directory.toRealPath();
        if (!real.startsWith(project.toRealPath())) {
            throw new IOException("目录的真实路径位于 Gradle 根项目外：" + directory);
        }
        return real;
    }

    /** 读取现有 UTF-8 文本，只把确实不存在的文件视为空。 */
    private static String readExisting(Path target) throws IOException {
        if (Files.isSymbolicLink(target)) {
            throw new IOException("文件是符号链接");
        }
        try {
            return Files.readString(target);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    /** 暂存完整内容并原子替换，发现读取后有别的写入时保留其改动。 */
    private static boolean replace(Path target, String original, String updated) throws IOException {
        if (original != null && !Files.isWritable(target)) {
            throw new IOException("文件不可写");
        }
        Path directory = target.getParent();
        Path staging = Files.createTempFile(directory, ".lombokplus-settings-", ".tmp");
        try {
            Files.writeString(staging, updated);
            String current = readExisting(target);
            if (updated.equals(current)) {
                return false;
            }
            if (!Objects.equals(original, current)) {
                throw new IOException("文件在读取后已被修改");
            }
            if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null) {
                var permissions = original == null ? PosixFilePermissions.fromString(NEW_FILE_PERMISSIONS)
                        : Files.getPosixFilePermissions(target, LinkOption.NOFOLLOW_LINKS);
                Files.setPosixFilePermissions(staging, permissions);
            }
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } finally {
            Files.deleteIfExists(staging);
        }
    }
}
