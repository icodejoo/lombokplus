# LombokPlus Support

IntelliJ IDEA 的 Java 编辑器通过 PSI 分析代码。`javac` 运行 lombokplus 后生成的成员需要在 PSI 中补充，编辑器才有相应的补全、跳转和高亮。安装插件后，IDEA 可以解析 `@Pick`、`@Omit` 及容器注解生成的字段、访问器、构造器和 `from(...)`。从生成成员跳转会定位到投影注解。

## 构建和安装

插件尚未发布到 JetBrains Marketplace。使用 JDK 21，在 `idea-plugin` 目录执行以下命令。

```powershell
.\gradlew.bat test --rerun --console=plain
.\gradlew.bat buildPlugin --console=plain
```

构建会优先读取 `-PideaPlatformPath=<IDEA 安装目录>`，其次读取环境变量 `IDEA_HOME`。指定本机 IntelliJ IDEA 2026.1.1 可加快构建并省去 IDE 下载。路径含空格时，给整个 Gradle 参数加引号。两个设置都未提供时，Gradle 默认下载固定版本 IntelliJ IDEA 2026.1.1，体积较大，首次构建会较慢。Linux 和 macOS 上使用 `./gradlew`。

IDEA 安装目录只读使用，测试沙箱位于 `build/idea-sandbox/`。插件面向 `261.*`（IDEA 2026.1 系列），因为轻量 Java PSI 实现需要随平台大版本重新验证。

在 IDEA 中打开 **Settings → Plugins → ⚙ → Install Plugin from Disk…**，选中 `build/distributions/lombokplus-idea-0.1.1.zip`。IDEA 提示重启时完成重启。

## Lombok 与注解处理

LombokPlus Support 提供投影成员。IDEA 的 Lombok 插件继续提供 `@Data`、`@ToString` 等 Lombok 注解的代码洞察，两个插件可以同时启用。仅使用投影功能时，IDEA Lombok 插件可以禁用。

实际生成 Java 成员仍由构建完成。按 [lombokplus 接入说明](../README.md#坐标与接入) 配置依赖，并保证 Lombok 在 lombokplus 之前出现在 `annotationProcessor` 路径上。通过 IDEA 委托 Gradle 构建时，Gradle 会运行配置好的注解处理器。使用 IDEA 自带构建器时，在 **Settings → Build, Execution, Deployment → Compiler → Annotation Processors** 勾选 **Enable annotation processing**。从 Gradle 导入时，`annotationProcessor` 上的 lombokplus 会随处理器配置导入。

### 复现 `without-lombok` 验证

在 `idea-plugin` 下执行以下步骤。示例用 PowerShell，`$ideaPath` 指向本机 IntelliJ IDEA 2026.1.1。

1. 准备测试沙箱。

   ```powershell
   $ideaPath = '<IDEA 安装目录>'
   .\gradlew.bat prepareTestSandbox "-PideaPlatformPath=$ideaPath" --console=plain
   ```

2. 在 `build/idea-sandbox/lombokplus-idea/IU-2026.1.1/config-test/disabled_plugins.txt` 中加入一行 `Lombook Plugin`（IDEA 自带 Lombok 插件的 ID）。文件不存在时先创建。
3. 跳过沙箱准备任务，用现有沙箱运行投影用例。

   ```powershell
   .\gradlew.bat test --rerun -x prepareTestSandbox --tests '*.testPickRecordAndUnannotatedControl' "-PideaPlatformPath=$ideaPath" --console=plain
   ```

4. 确认测试通过，并在同一沙箱的 `log-test/idea.log` 中查看 `Disabled plugins: Lombok`。验证后删除第 2 步添加的行，再运行常规测试。

## 已知限制

- 投影配置和来源 getter 的诊断由构建报告。工厂参数、返回类型和构造签名对编辑器可见，判空和取值行为由编译器生成。
- IDEA 的 `PsiClass.getRecordComponents()` 只返回手写组件，读取该列表的功能（例如 record 解构）也以源码头为准。IDEA 还会保留基于手写组件合成的原构造器，编辑器可能接受编译器会拒绝的短参数调用。编译后的 Java `Class.getRecordComponents()` 会返回 lombokplus 实际生成的组件和手写组件。
- `from = X.class` 必须是可解析的类字面量。泛型来源可以投影 `List<String>` 等具体字段。类字面量无法绑定来源的类型参数，选中 `T` 或 `List<T>` 这类字段时，编辑器跳过该投影，编译器会给出诊断。
- `fields` 和 `alias` 的每一项只支持单个字符串字面量。对于 `fields = {"na" + "me"}`，javac 会折叠为 `"name"`，ECJ 和本插件会忽略这类拼接表达式。用 javac 编译可以通过，IDE 中引用缺失的生成成员时可能标红。
- 与 IDEA 自带 Lombok 插件的 `@Data` 共存时，如果目标类没有手写的 `final` 字段，Lombok 插件可能补出无参构造器，使 IDEA 接受 `new UserVO()`。javac 下 lombokplus 先注入投影构造器，`@Data` 跳过构造器生成，该无参调用会编译失败。这是根据 Lombok 源码作出的推断，尚未实测。

许可证为 Apache-2.0，随插件 jar 提供。
