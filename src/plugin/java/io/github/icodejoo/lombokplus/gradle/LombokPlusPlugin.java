package io.github.icodejoo.lombokplus.gradle;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;
import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.Dependency;
import org.gradle.api.artifacts.ResolutionStrategy;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.file.RegularFile;
import org.gradle.api.initialization.dsl.ScriptHandler;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.plugins.ide.eclipse.EclipsePlugin;
import org.gradle.plugins.ide.eclipse.model.EclipseModel;

/** 为 Java 源码集配置 LombokPlus，并接入 Eclipse 项目同步。 */
public final class LombokPlusPlugin implements Plugin<Project> {
    /** 与处理器验证版本同步的默认值。 */
    private static final String DEFAULT_LOMBOK_VERSION = "1.18.48";
    /** 官方 Lombok 的 Maven group。 */
    private static final String LOMBOK_GROUP = "org.projectlombok";
    /** 官方 Lombok 的 Maven artifact 名。 */
    private static final String LOMBOK_MODULE = "lombok";
    /** Gradle 属性形式的安装路径覆盖。 */
    private static final String AGENT_FILE_PROPERTY = "lombokplus.agentFile";
    /** Gradle 属性形式的 OpenIDEA 开关覆盖。 */
    static final String OPEN_IDEA_PROPERTY = "lombokplus.openidea";
    /** Gradle 属性形式的智能体指引开关覆盖。 */
    static final String AGENTS_PROPERTY = "lombokplus.agents";
    /** Gradle 属性形式的智能体指引语言覆盖。 */
    private static final String AGENTS_LANGUAGE_PROPERTY = AGENTS_PROPERTY + ".language";
    /** 扩展名和默认代理目录名共用的项目名称。 */
    private static final String EXTENSION_NAME = "lombokplus";
    /** 用于跨项目查找本插件的公开 ID。 */
    private static final String PLUGIN_ID = "io.github.icodejoo." + EXTENSION_NAME;
    /** 用户手动运行的严格安装任务名。 */
    static final String INSTALL_TASK = "installEditorAgent";
    /** IDE 同步专用任务名的后缀。 */
    private static final String SYNC_SUFFIX = "OnSync";
    /** 仅为 IDE 同步注册的宽松安装任务名。 */
    private static final String SYNC_INSTALL_TASK = INSTALL_TASK + SYNC_SUFFIX;
    /** 用户手动运行的 OpenIDEA 配置任务名。 */
    private static final String CONFIGURE_TASK = "configureOpenIdea";
    /** IDE 同步配置依赖宽松安装，单独注册以免改变手动任务的依赖。 */
    private static final String SYNC_CONFIGURE_TASK = CONFIGURE_TASK + SYNC_SUFFIX;
    /** 用户手动运行的智能体指引生成任务名。 */
    static final String AGENTS_TASK = "generateAgentsGuide";
    /** IDE 同步使用的宽松指引生成任务名。 */
    private static final String SYNC_AGENTS_TASK = AGENTS_TASK + SYNC_SUFFIX;
    /** 中文指引的语言标识与无效值回退。 */
    private static final String DEFAULT_GUIDE_LANGUAGE = "zh";
    /** 英文指引的语言标识。 */
    static final String ENGLISH_GUIDE_LANGUAGE = "en";
    /** 默认代理文件名，也用来识别设置中的旧代理。 */
    static final String AGENT_FILENAME = "lombokplus-agent.jar";
    /** 插件以真实 JAR 为分发单元。 */
    static final String JAR_SUFFIX = ".jar";
    /** 在扩展类字节中识别 Gradle 内部类型及其他 Gradle 包引用。 */
    private static final String GRADLE_REFERENCE = "org/gradle/";
    /** Gradle 非 agent 模式可能为插桩副本加上的文件名前缀。 */
    private static final String INSTRUMENTED_PREFIX = "instrumented-";
    /** 插件类条目用于核实回退候选确实提供本插件。 */
    private static final String PLUGIN_CLASS = InstallEditorAgent.GRADLE_PACKAGE + "LombokPlusPlugin.class";

    /** 创建供 Gradle 插件容器加载的实例。 */
    public LombokPlusPlugin() {}

    /**
     * 配置 Java 和 Eclipse 插件以及本插件的扩展与任务。
     * @param project 应用插件的 Gradle 项目
     */
    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(JavaPlugin.class);
        project.getPluginManager().apply(EclipsePlugin.class);

        File selfJar = codeJar(project);
        var extension = project.getExtensions().create(EXTENSION_NAME, LombokPlusExtension.class);
        var version = extension.getLombokVersion().convention(DEFAULT_LOMBOK_VERSION);
        extension.getGenerateAgentsGuide().convention(true);
        extension.getAgentsGuideLanguage().convention(DEFAULT_GUIDE_LANGUAGE);
        var layout = project.getLayout();
        var projectDirectory = layout.getProjectDirectory();
        var defaultAgentFile = project.getProviders().systemProperty("user.home")
                .map(home -> new File(home, "." + EXTENSION_NAME + "/" + AGENT_FILENAME));
        var agentFile = project.getProviders().gradleProperty(AGENT_FILE_PROPERTY)
                .map(path -> projectDirectory.file(path).getAsFile())
                .orElse(defaultAgentFile);
        extension.getAgentFile().convention(layout.file(agentFile));

        var configurations = project.getConfigurations();
        var dependencies = project.getDependencies();
        var selfDependency = dependencies.create(project.files(selfJar));
        var sourceSets = project.getExtensions().getByType(JavaPluginExtension.class).getSourceSets();
        sourceSets.configureEach(sourceSet -> {
            configureDependencySet(configurations.getByName(sourceSet.getCompileOnlyConfigurationName()),
                    dependencies, version, selfDependency);
            var processorPath = configurations.getByName(sourceSet.getAnnotationProcessorConfigurationName());
            configureDependencySet(processorPath, dependencies, version, selfDependency);
            // Gradle 默认把根项目的文件依赖排在模块前面。处理器路径用依赖优先顺序，
            // 让 Lombok 从后续的插件 JAR 发现扩展 SPI，且不改变普通编译类路径的解析策略。
            processorPath.getResolutionStrategy().sortArtifacts(ResolutionStrategy.SortOrder.DEPENDENCY_FIRST);
        });

        var main = sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME);
        var processors = configurations.getByName(main.getAnnotationProcessorConfigurationName());
        // 项目处理器路径没有 Lombok 时，才按扩展中的版本单独解析。
        var fallback = configurations.detachedConfiguration();
        fallback.getDependencies().addLater(version.map(value -> lombokDependency(dependencies, value)));
        var official = artifacts(processors).map(LombokPlusPlugin::findLombokJar)
                .orElse(artifacts(fallback).map(LombokPlusPlugin::findLombokJar));
        var officialFile = layout.file(official);
        var editorFiles = project.getGradle().getSharedServices().registerIfAbsent(
                EXTENSION_NAME + "EditorFiles", EditorFiles.class, spec -> spec.getMaxParallelUsages().set(1));
        for (String name : new String[] {INSTALL_TASK, SYNC_INSTALL_TASK}) {
            project.getTasks().register(name, InstallEditorAgent.class, task -> {
                task.setGroup("build");
                task.setDescription("生成并安装供 OpenIDEA Java 语言服务使用的合并代理");
                task.getOfficialLombok().set(officialFile);
                task.getExtensionJar().fileValue(selfJar);
                task.getAgentFile().set(extension.getAgentFile());
                task.getLenient().set(name.equals(SYNC_INSTALL_TASK));
                task.usesService(editorFiles);
                task.doNotTrackState("代理存于用户目录，运行时比较字节并处理 Java 语言服务占用");
            });
        }
        var eclipse = project.getExtensions().getByType(EclipseModel.class);
        eclipse.synchronizationTasks(project.getTasks().named(SYNC_INSTALL_TASK));
        Project root = project.getRootProject();
        var rootDirectory = root.getLayout().getProjectDirectory();
        var generateGuide = project.getTasks().register(AGENTS_TASK, GenerateAgentsGuide.class);
        var configureOpenIdea = project.getTasks().register(CONFIGURE_TASK, ConfigureOpenIdea.class, task -> {
            task.setGroup("编辑器");
            task.setDescription("更新 OpenIDEA 项目的 Java 语言服务启动参数");
            task.getWriteSettings().set(ConfigureOpenIdea.WriteMode.DISABLED);
        });
        // 在配置期冻结目录和代理的具体值，配置缓存重放时不会访问 Project。
        project.getGradle().projectsEvaluated(ignored -> {
            Project settings = hasLombokPlus(root) ? root : project;
            var writeMode = openIdeaMode(project, settings);
            boolean configureIde = writeMode != ConfigureOpenIdea.WriteMode.DISABLED;
            boolean generate = !Boolean.FALSE.equals(readSwitch(project, settings, AGENTS_PROPERTY,
                    "getGenerateAgentsGuide", "AGENTS.md 生成"));
            String language = generate ? guideLanguage(project, settings) : DEFAULT_GUIDE_LANGUAGE;
            TaskProvider<GenerateAgentsGuide> syncGuide = generate
                    ? project.getTasks().register(SYNC_AGENTS_TASK, GenerateAgentsGuide.class) : null;
            generateGuide.configure(task -> {
                task.configure(rootDirectory, selfJar, language, false, generate);
                task.usesService(editorFiles);
            });
            if (syncGuide != null) {
                syncGuide.configure(task -> {
                    task.configure(rootDirectory, selfJar, language, true, true);
                    task.usesService(editorFiles);
                    // 仅约束同一次同步中的顺序，单独生成指引时无需安装代理。
                    task.mustRunAfter(SYNC_INSTALL_TASK);
                    if (configureIde) {
                        task.mustRunAfter(SYNC_CONFIGURE_TASK);
                    }
                });
                eclipse.synchronizationTasks(syncGuide);
            }
            if (!configureIde) {
                return;
            }
            var projects = root.getAllprojects().stream().sorted(Comparator.comparing(Project::getPath)).toList();
            var roots = projects.stream().filter(candidate -> candidate.getPlugins().hasPlugin(JavaPlugin.class))
                    .flatMap(candidate -> candidate.getExtensions().getByType(JavaPluginExtension.class)
                            .getSourceSets().stream())
                    .flatMap(sourceSet -> sourceSet.getJava().getSrcDirs().stream()).distinct().toList();
            // 根设置只能引用一个代理。不同目标时，以启用了写入的首个项目为准。
            var first = settings == root ? root : projects.stream().filter(LombokPlusPlugin::hasLombokPlus)
                    .filter(candidate -> openIdeaMode(candidate, candidate) != ConfigureOpenIdea.WriteMode.DISABLED)
                    .findFirst().orElse(project);
            File agent = resolvedAgentFile(first);
            Project installer = agent.equals(resolvedAgentFile(project)) ? project : first;
            var sync = project.getTasks().register(SYNC_CONFIGURE_TASK, ConfigureOpenIdea.class);
            eclipse.synchronizationTasks(sync);
            for (var configure : List.of(configureOpenIdea, sync)) {
                String installName = configure == sync ? SYNC_INSTALL_TASK : INSTALL_TASK;
                var install = installer.getTasks().named(installName);
                configure.configure(task -> {
                    task.dependsOn(install);
                    task.getWriteSettings().set(writeMode);
                    task.getProjectDirectory().set(rootDirectory);
                    task.getAgentFile().fileValue(agent);
                    task.getSourceDirectories().from(roots);
                    task.usesService(editorFiles);
                    task.doNotTrackState("设置文件可能随时被用户编辑，任务只在内容变化时写入");
                });
            }
        });
    }

    /** 判断候选项目是否应用了本插件，包括通过实现类应用的方式。 */
    private static boolean hasLombokPlus(Project project) {
        return project.getPluginManager().hasPlugin(PLUGIN_ID) || project.getPlugins().stream()
                .anyMatch(plugin -> LombokPlusPlugin.class.getName().equals(plugin.getClass().getName()));
    }

    /** 区分 OpenIDEA 默认开启、显式开启和关闭，供任务判断是否允许在 Git 状态不明时写入。 */
    private static ConfigureOpenIdea.WriteMode openIdeaMode(Project project, Project settings) {
        Boolean enabled = readSwitch(project, settings, OPEN_IDEA_PROPERTY, "getWriteOpenIdeaSettings", "OpenIDEA 自动配置");
        if (enabled == null) {
            return ConfigureOpenIdea.WriteMode.DEFAULT;
        }
        return enabled ? ConfigureOpenIdea.WriteMode.ENABLED : ConfigureOpenIdea.WriteMode.DISABLED;
    }

    /** 优先读取 Gradle 属性，无效值告警并关闭，扩展未设置时保留空值供调用方解释。 */
    private static Boolean readSwitch(Project project, Project settings, String key, String getter, String feature) {
        String value = project.getProviders().gradleProperty(key).getOrNull();
        if (value == null) {
            return extensionValue(settings, getter, Boolean.class);
        }
        boolean enabled = Boolean.parseBoolean(value);
        if (!enabled && !Boolean.FALSE.toString().equalsIgnoreCase(value)) {
            project.getLogger().warn("Gradle 属性 {} 的值“{}”无效，只接受 true 或 false，已关闭{}。",
                    key, value, feature);
        }
        return enabled;
    }

    /** 按开关相同的项目优先级读取语言，并把无效值回退为中文。 */
    private static String guideLanguage(Project project, Project settings) {
        String language = project.getProviders().gradleProperty(AGENTS_LANGUAGE_PROPERTY).getOrNull();
        if (language == null) {
            language = extensionValue(settings, "getAgentsGuideLanguage", String.class);
        }
        if (DEFAULT_GUIDE_LANGUAGE.equals(language) || ENGLISH_GUIDE_LANGUAGE.equals(language)) {
            return language;
        }
        project.getLogger().warn("AGENTS.md 指引语言“{}”无效，只接受 zh 或 en，已使用中文。", language);
        return DEFAULT_GUIDE_LANGUAGE;
    }

    /** 在配置期将代理路径解析为可供各项目比较的绝对路径。 */
    private static File resolvedAgentFile(Project project) {
        return extensionValue(project, "getAgentFile", RegularFile.class).getAsFile()
                .toPath().toAbsolutePath().normalize().toFile();
    }

    /** 通过扩展名和属性 getter 取值，跨项目时只依赖 Gradle 公共的 Provider 类型。 */
    private static <T> T extensionValue(Project project, String getter, Class<T> valueType) {
        Object extension = project.getExtensions().getByName(EXTENSION_NAME);
        try {
            var provider = (Provider<?>) extension.getClass().getMethod(getter).invoke(extension);
            return valueType.cast(provider.getOrNull());
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException failure) {
            throw new GradleException("无法读取 " + project.getPath() + " 的 lombokplus 扩展属性：" + getter, failure);
        }
    }

    /** 将同一个构建内涉及全局代理或根项目文件的写入串行化。 */
    abstract static class EditorFiles implements BuildService<BuildServiceParameters.None> {}

    /** 等使用方声明完成后再补依赖，保持官方 Lombok 在扩展处理器之前。 */
    private static void configureDependencySet(Configuration configuration, DependencyHandler handler,
                                               Property<String> version, Dependency selfDependency) {
        configuration.withDependencies(dependencies -> {
            boolean declared = dependencies.stream().anyMatch(LombokPlusPlugin::isLombokDependency)
                    || configuration.getExtendsFrom().stream()
                    .flatMap(parent -> parent.getAllDependencies().stream())
                    .anyMatch(LombokPlusPlugin::isLombokDependency);
            if (!declared) {
                dependencies.add(lombokDependency(handler, version.get()));
            }
            dependencies.add(selfDependency);
        });
    }

    /** 判断使用方声明的坐标是否是官方 Lombok。 */
    private static boolean isLombokDependency(Dependency dependency) {
        return LOMBOK_GROUP.equals(dependency.getGroup()) && LOMBOK_MODULE.equals(dependency.getName());
    }

    /** 按扩展配置的版本创建官方 Lombok 依赖。 */
    private static Dependency lombokDependency(DependencyHandler handler, String version) {
        return handler.create(LOMBOK_GROUP + ":" + LOMBOK_MODULE + ":" + version);
    }

    /** 容忍无关处理器缺失，使 IDE 同步仍能尝试安装代理。 */
    private static Provider<Set<ResolvedArtifactResult>> artifacts(Configuration configuration) {
        return configuration.getIncoming().artifactView(view -> view.setLenient(true))
                .getArtifacts().getResolvedArtifacts();
    }

    /** 按模块身份优先找到官方 JAR，也接受手工加入处理器路径的版本化 Lombok JAR。 */
    private static File findLombokJar(Set<ResolvedArtifactResult> artifacts) {
        File localJar = null;
        for (var artifact : artifacts) {
            File file = artifact.getFile();
            String name = file.getName();
            if (!name.startsWith(LOMBOK_MODULE + "-") || !name.endsWith(JAR_SUFFIX)) {
                continue;
            }
            if (artifact.getId().getComponentIdentifier() instanceof ModuleComponentIdentifier module) {
                if (LOMBOK_GROUP.equals(module.getGroup()) && LOMBOK_MODULE.equals(module.getModule())) {
                    return file;
                }
            } else if (Character.isDigit(name.charAt(LOMBOK_MODULE.length() + 1)) && localJar == null) {
                localJar = file;
            }
        }
        return localJar;
    }

    /** 获取携带插件、注解与处理器的同一个发布 JAR。 */
    private static File codeJar(Project project) {
        var source = LombokPlusPlugin.class.getProtectionDomain().getCodeSource();
        if (source != null) {
            try {
                var file = new File(source.getLocation().toURI());
                if (file.isFile() && file.getName().endsWith(JAR_SUFFIX)) {
                    return uninstrumentedJar(project, file);
                }
            } catch (URISyntaxException | IllegalArgumentException failure) {
                throw new GradleException("无法定位 LombokPlus 插件 JAR", failure);
            }
        }
        throw new GradleException("LombokPlus 插件需要从构建出的 JAR 加载，不能使用类目录");
    }

    /** 检查加载来源，遇到插桩副本时尝试使用构建脚本 classpath 中的原制品。 */
    private static File uninstrumentedJar(Project project, File file) {
        try {
            if (!hasGradleReference(file)) {
                return file;
            }
        } catch (IOException failure) {
            throw new GradleException("无法检查 LombokPlus 插件 JAR：" + file, failure);
        }
        var failure = new GradleException("拿到了被 Gradle 插桩的 LombokPlus 副本，请使用默认的 Gradle 配置运行，或反馈问题：" + file);
        try {
            var classpath = project.getBuildscript().getConfigurations().getByName(ScriptHandler.CLASSPATH_CONFIGURATION);
            for (var artifact : classpath.getIncoming().artifactView(view -> view.setLenient(true)).getFiles()) {
                String name = artifact.getName();
                if (!artifact.equals(file) && artifact.isFile() && name.endsWith(JAR_SUFFIX)
                        && (file.getName().equals(name) || file.getName().equals(INSTRUMENTED_PREFIX + name))
                        && !hasGradleReference(artifact)) {
                    try (var jar = new ZipFile(artifact)) {
                        if (jar.getEntry(PLUGIN_CLASS) != null) {
                            return artifact;
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException unavailable) {
            failure.addSuppressed(unavailable);
        }
        throw failure;
    }

    /** Gradle 插件子包本来就依赖 Gradle，检查范围只包含处理器与注解类。 */
    private static boolean hasGradleReference(File file) throws IOException {
        try (var jar = new ZipFile(file)) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith(InstallEditorAgent.EXTENSION_PACKAGE)
                        && !name.startsWith(InstallEditorAgent.GRADLE_PACKAGE) && name.endsWith(".class")) {
                    try (var input = jar.getInputStream(entry)) {
                        // 常量池中的二进制类名和描述符包含同样的 ASCII 字节。
                        if (new String(input.readAllBytes(), StandardCharsets.ISO_8859_1).contains(GRADLE_REFERENCE)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }
    }
}
