# lombokplus

`lombokplus` 从实体和已有 VO 的实例字段生成 VO。来源字段的类型只写一次，Gradle 用 javac 编译，OpenIDEA 的 jdtls 用 ECJ 识别生成的成员。[IntelliJ IDEA 插件](idea-plugin/README.md)提供生成成员的编辑器支持。

## Pick 和 Omit

```java
import com.example.domain.User;
import io.github.icodejoo.lombokplus.Omit;
import io.github.icodejoo.lombokplus.Pick;

@Pick(from = User.class, fields = {"id", "username"})
public record UserVO() {}
```

```java
@Omit(from = User.class, fields = {"password", "status"})
public record AdminUserVO() {}
```

- `@Pick` 按 `fields` 的书写顺序保留字段。`@Omit` 按来源声明顺序保留排除清单外的所有实例字段。排除清单为空时保留全部实例字段。普通类的声明顺序和 Lombok 生成的 `toString()` 顺序一致。
- 投影保留实例字段的基本类型、数组和泛型参数，例如 `List<String>`。生成字段不复制来源注解。
- 目标可以是 record 或普通类。record 获取组件、访问器和规范构造器。普通类获取 `private final` 字段、公开 getter 和全参构造器。生成的字段和访问器名称需要留给生成器。手写构造器及手写 `from` 会收到编译诊断。
- `UserVO.from(user)` 返回 VO，来源为 `null` 时返回 `null`。普通来源的基本类型 `boolean` 用 `isX()`，其他类型用 `getX()`。来源是 record 时用 `x()`。支持 Lombok 的默认 getter 命名，例如 `@Data`。`@Accessors` 自定义命名和缺少 getter 时，由编译器报告找不到方法。

## 额外组件与多级投影

```java
@Pick(from = User.class, fields = {"id", "username"})
public record UserVO(Integer sex) {}

@Pick(from = UserVO.class, fields = {"id", "username", "sex"})
public record UserVO2(Integer age) {}

@Omit(from = UserVO2.class, fields = {"username"})
public record UserVO3() {}
```

- 生成组件在前，手写组件按声明顺序追加。手写组件保留注解，record 体内可以声明自己的方法和静态字段。额外组件仅对 record 开放。
- `UserVO.from(user, sex)` 和 `UserVO2.from(vo, age)` 先接收来源，再接收额外组件值。仅对来源参数判空。上例的规范构造器为 `UserVO2(Long id, String username, Integer sex, Integer age)`。
- 来源也可以是投影类型。每一级按该来源的最终字段顺序读取，包括其生成字段与手写组件。工厂通过该级直接来源的访问器取值。字段结算与源码编译顺序无关。
- 来源存在投影错误时，下游的 `from` 指向出错的直接来源。环成员的 `from` 会显示完整环路径。

## 多个来源

```java
@Pick(from = Order.class, fields = {"orderNo", "amount"})
@Omit(from = User.class, fields = {"id", "password", "status"})
public record OrderVO() {}
```

生成字段和前置来源参数按注解书写顺序合并。额外 record 组件及其参数接在最后。来源可以混用实体和已有投影。同一注解可用容器 `@Picks({@Pick(...), @Pick(...)})` 或 `@Omits({@Omit(...), @Omit(...)})` 表达。任一来源为 `null` 时，工厂直接返回 `null`，各来源的 getter 都不会执行。合并后的最终字段名必须唯一，可通过别名解决来源间的重名。

## 字段别名

`@Pick` 在 `fields` 中用 `原名:新名` 为选中的字段起别名。下面的组件顺序是 `id`、`amount`、`userId`、`name`。`OrderVO.from(order, user)` 从订单读取 `id`，从用户读取另一个 `id` 并写入 `userId`。

```java
@Pick(from = Order.class, fields = {"id", "amount"})
@Pick(from = User.class, fields = {"id:userId", "name"})
public record OrderVO() {}
```

`@Omit` 在 `alias` 中为保留的字段起别名，`fields` 只填写要排除的原名。保留字段仍按来源声明顺序生成。

```java
@Omit(from = User.class, fields = {"password"}, alias = {"id:userId"})
public record InternalUserVO() {}
```

- 方向是 **`原名:新名`**，与 JS/TS 的解构方向一致。GraphQL 字段别名和 MongoDB 投影把输出名写在左边，方向相反。
- 每条别名恰有一个冒号，两侧去除首尾空白后都须有内容。原名须与有效字段大小写一致。新名须为合法的 Java 标识符，避开关键字及 `true`、`false`、`null`，不得含 Java 会忽略的字符，且应与原名不同。record 目标还须遵守 Java 对组件名的限制。
- 一个来源字段只能选取一次，`@Omit.alias` 也只能为同一原名声明一次。别名后的最终名不能与其他生成字段或手写 record 组件重名。
- record 组件、class 字段及其访问器使用最终名。工厂通过直接来源的原名访问器取值。下一级投影引用上一级的最终名，例如 `fields = {"userId:uid"}`。

## 编译错误

`fields` 和 `alias` 写字符串字面量。不存在或重复的字段会圈出对应字面量，字段不存在时同时列出可用字段。空 Pick 和同名手写成员会被拒绝。最终名重名时优先圈出别名字面量，普通选中字段与额外组件重名时圈出组件声明。

## 字段选择由使用者负责

来源新增的实例字段会随 `@Omit` 自动进入投影。对外输出的 VO 建议用 `@Pick` 白名单显式列出要公开的字段。这是写法建议，编译器不会检查字段是否适合公开。

## Lombok 注解组合

| 目标上的附加注解 | javac 和 ECJ |
| --- | --- |
| `@Data`、`@EqualsAndHashCode`、`@ToString` | 支持各注解原本适用的目标类型。 |
| `@Builder`、`@SuperBuilder`、`@Value`、`@With`、`@AllArgsConstructor`、`@NoArgsConstructor`、`@RequiredArgsConstructor` | 在冲突注解处报 `@Pick` 或 `@Omit` 暂不支持同用。 |

## 新工程使用（Gradle 插件）

在 `build.gradle.kts` 的 `plugins` 中添加插件，版本使用实际发布的版本。插件尚未发布到 Gradle Plugin Portal，本地和 JitPack 接入方式见 [发布说明](PUBLISHING.md#发布-gradle-插件)。

```kotlin
plugins {
    java
    id("io.github.icodejoo.lombokplus") version "<版本>"
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}
```

项目的依赖仓库需要能解析 Lombok，例如配置 `mavenCentral()`。插件为主、测试和自定义源码集自动配置 `compileOnly` 与 `annotationProcessor`，并沿用这些配置中已声明的 Lombok。其余情况使用默认版本 `1.18.48`，可通过 `lombokplus { lombokVersion.set("…") }` 指定其他版本。

插件还提供 OpenIDEA 编辑器代理和项目配置，并默认在根项目维护供 AI 智能体阅读的 `AGENTS.md` 指引。

插件要求 **Gradle 9.1 或更高版本**，编译项目需要 JDK 25 工具链。插件类按 Java 17 编译，低于 JDK 25 的消费者仍可解析依赖，但用低版本 JDK 加载处理器时会报字节码版本错误。已用 Gradle 9.1.0 和 9.9.3 在 JDK 17 守护进程下通过插件标记加载插件，并用 JDK 25 工具链编译。Gradle 8.14.3 在加载插件前扫描主 JAR，会因其中的 Java 25 处理器字节码报 `Unsupported class file major version 69`。处理器将来提升字节码版本时，消费工程的 Gradle 最低版本也要随之提升。

### 一次性配置 OpenIDEA

1. 同步 Gradle 项目。插件注册了 Eclipse Buildship 同步任务，会在 IDE 同步时尽力生成代理。OpenIDEA 的 jdtls 是否会执行这个任务尚未实测。同步未生成代理时，在消费项目运行 `./gradlew installEditorAgent`。
2. 在 OpenIDEA 全局设置 **Java → JVM options** 加上 `-javaagent:<user.home>/.lombokplus/lombokplus-agent.jar`，把 `<user.home>` 换成你的用户主目录。此设置会替换 jdtls 的默认 JVM 参数，请把默认的 GC 和堆参数一并保留。路径含空格时将整个 `-javaagent:…` 参数用引号括起来。全局方式没有按项目生效的 `-Dlombokplus.sourceRoots`，需要按项目配置时可用下文的自动写入。
3. 重启 Java 语言服务。升级后若安装提示文件占用，先停止 Java 语言服务，重跑 `./gradlew installEditorAgent`，再启动服务。

多个项目共用这个全局代理文件。各项目使用的 Lombok 版本不同时，以最后一次成功同步或手动生成的代理为准。

手动运行 `installEditorAgent` 时，安装 I/O 错误或合并失败会使任务失败。IDE 同步使用宽松任务 `installEditorAgentOnSync`，这些错误会降级为告警。目标文件被语言服务占用时，两种任务都会保留文件并告警。

如需另存代理，可用 `-Plombokplus.agentFile=<路径>` 覆盖默认位置，或在插件扩展中用 `lombokplus { agentFile.set(layout.projectDirectory.file("路径")) }` 指定文件。路径必须以 `.jar` 结尾。已有文件只有包含 Lombok 代理入口时才会被覆盖。OpenIDEA 的 `-javaagent:` 需指向实际输出路径。

### 自动写入 OpenIDEA 配置（默认开启）

默认通过 Eclipse 的同步模型接入自动配置，先运行 `installEditorAgentOnSync` 安装代理，再运行 `configureOpenIdeaOnSync` 写入设置。IDE 同步时会尽力触发，尚未在 OpenIDEA 中实测。如果同步没有生成配置，可运行 `./gradlew configureOpenIdea`，它会先运行严格安装任务。

任务由 Eclipse / Buildship 系编辑器的 Gradle 同步触发（包括使用该同步模型的 OpenIDEA jdtls），也可手动运行。IntelliJ IDEA 的 Gradle 同步不会运行 Eclipse 同步任务。可以用 `-Plombokplus.openidea=false` 关闭写入，也可以在消费工程的 `build.gradle.kts` 中设置以下开关。

```kotlin
lombokplus {
    writeOpenIdeaSettings.set(false)
}
```

Groovy 脚本可写 `lombokplus { writeOpenIdeaSettings = false }`。团队成员使用不同编辑器时，建议在共享的 `build.gradle.kts` 中显式关闭，需要自动写入的成员可用 `-Plombokplus.openidea=true` 覆盖。Gradle 属性优先于扩展设置，无效值会告警并按关闭处理。

任务在 Gradle 根项目的 `.openidea/settings.toml` 中**只维护 `[languages.java]` 下的 `jdtlsVmArgs` 一个键**。首次添加时会带上 OpenIDEA 默认的 GC 和堆参数、代理路径，以及整个构建中所有应用 Java 插件的项目里实际存在的 Java 源码根。多个项目配置不同的代理路径时，根设置使用按 Gradle 项目路径排序后首个启用自动写入的项目的代理。遇到单引号、多行字符串、重复键等不支持的写法，或代理、源码路径含空白字符，任务会告警并保留原文件。

任务会整体维护 `-Dlombokplus.sourceRoots=`，请勿手改这一项。文件名为 `lombokplus-agent.jar` 的代理参数会自动替换。若旧代理用了自定义文件名，变更 `agentFile` 的路径时会保留旧参数并追加新值。建议代理保留默认文件名。其余 JVM 参数、键和注释会保留。

如果根项目的 Git 索引确认设置文件已受版本控制，任务会保留原文件。刚 `git init`、尚无提交的仓库即使还没有索引，也属于可确认未跟踪的状态，默认会正常写入。确认未跟踪时，任务会尝试把设置文件加入 `.git/info/exclude`，即使设置内容已经正确。找不到根项目的 `.git` 时允许写入。

若 `.git` 是工作树或子模块的指针文件，索引缺失且无法确认仓库尚无提交（例如仓库已有提交），或索引不可读、无法识别，默认跳过写入并给出手动配置参数。确需写入时，可用 `writeOpenIdeaSettings.set(true)` 或 `-Plombokplus.openidea=true` 显式开启。

写入时会在 `.openidea/` 内创建一份含 `*` 的 `.gitignore`，避免 Git 默认纳入目录里的本机文件。已有 `.openidea/.gitignore` 会原样保留，其内容由项目维护。

`-javaagent:` 是 jdtls 的启动参数。首次写入后，**仍需在 OpenIDEA 重启一次 Java 语言服务**，让 jdtls 加载代理和项目的源码根参数。

#### 一次性全局设置与自动写入

自动写入是默认方式，会为每个工程维护自己的代理路径和源码根。也可以配置一次全局代理并重启服务，再关闭项目级自动写入。新工程会从第一次启动起沿用全局参数，无需为每个新工程重启。需要按工程传入源码根时，保持该工程的自动写入开启。

### 自动生成 AGENTS.md（默认开启）

`generateAgentsGuide` 在 Gradle 根项目生成一份 `AGENTS.md`，说明 AI 智能体如何使用 `@Pick` 和 `@Omit`。多模块项目共用根目录中的文件。该文件可随工程一起提交进仓库，指引只有通用说明和插件版本号，不含本机信息。

没有 `AGENTS.md`，或文件只有空白时，任务创建标题和带有 `BEGIN lombokplus`、`END lombokplus` 标记的指引区块。有文件但没有该区块时，任务在末尾追加区块。如果该文件已受跟踪，追加会产生版本控制改动。已有区块时，任务更新起始标记的提示和正文，区块外的字节原样保留。插件每次升级都会更新区块里的版本行。原有区块的行尾和末尾换行状态会保留，内容一样就跳过写入。请把自定义说明写在区块外，完整的起止标记只用于受管区块，避免在其他地方（包括代码块）贴出标记行。发现标记异常、文件非 UTF-8、文件是符号链接、文件被占用或只读时，任务保留文件并告警。

在消费工程运行 `./gradlew generateAgentsGuide` 可手动生成。开启时，插件也会通过 Eclipse 同步模型注册宽松任务 `generateAgentsGuideOnSync`，由支持该模型的 IDE 同步尽力触发，生成失败会给出告警。自动触发尚未在 OpenIDEA 中实测。**IntelliJ IDEA 的 Gradle 同步不会执行这个任务，需要手动运行 `./gradlew generateAgentsGuide`。** `compileJava` 和 `build` 不触发生成。

用 `-Plombokplus.agents=false` 关闭生成，或在消费工程的 `build.gradle.kts` 设置 `generateAgentsGuide.set(false)`。默认指引为中文，用 `-Plombokplus.agents.language=en` 或 `agentsGuideLanguage.set("en")` 切换英文。

```kotlin
lombokplus {
    generateAgentsGuide.set(false) // 关闭自动生成
    agentsGuideLanguage.set("en")  // 启用生成时使用英文
}
```

Groovy 脚本可写 `lombokplus { generateAgentsGuide = false }` 和 `lombokplus { agentsGuideLanguage = 'en' }`。Gradle 属性优先于扩展设置。无效的开关值会告警并关闭生成，无效的语言会告警并使用中文。

### 多模块设置

根项目应用 lombokplus 时，从任一子项目触发任务都按根项目的 `writeOpenIdeaSettings`、`generateAgentsGuide` 和 `agentsGuideLanguage` 设置执行。根项目未应用时，按触发任务的项目自身设置执行。`lombokplus.openidea`、`lombokplus.agents` 和 `lombokplus.agents.language` 三个 Gradle 属性仍优先。

## 手写依赖

当前版本 `0.1.2` 是预发布，尚未发布到 Maven Central。可通过 JitPack 使用，坐标是 `com.github.icodejoo.lombokplus:lombokplus:v0.1.2`（版本写 Git 标签，不要用会漂移的分支名），需要在消费工程的 `repositories` 里加入 JitPack 并限定只放行这一个 group。预期的 Maven Central 坐标是 `io.github.icodejoo:lombokplus:0.1.2`，发布后再改用。

```kotlin
repositories {
    mavenCentral()
    // JitPack 对含多个制品的项目用 com.github.<用户>.<仓库> 作为 group，只放行这一个 group
    maven("https://jitpack.io") { content { includeGroup("com.github.icodejoo.lombokplus") } }
}

dependencies {
    val lombok = "org.projectlombok:lombok:1.18.48"
    val lombokplus = "com.github.icodejoo.lombokplus:lombokplus:v0.1.2"

    compileOnly(lombok)
    compileOnly(lombokplus)
    annotationProcessor(lombok)
    annotationProcessor(lombokplus)
    testCompileOnly(lombok)
    testCompileOnly(lombokplus)
    testAnnotationProcessor(lombok)
    testAnnotationProcessor(lombokplus)
}
```

使用方需提供 Lombok，并把它放在两个处理器路径的前面。上例的 Lombok 版本与当前处理器的验证版本一致。

### 作为同一构建的子项目接入

把本仓库放进你的多模块 Gradle 工程，`settings.gradle.kts` 里 `include(":lombokplus")`。消费模块的常规和测试编译都需要注解以及对应的处理器路径。

```kotlin
dependencies {
    compileOnly("org.projectlombok:lombok:1.18.48")
    compileOnly(project(":lombokplus"))
    annotationProcessor("org.projectlombok:lombok:1.18.48")
    annotationProcessor(project(":lombokplus"))
    testCompileOnly("org.projectlombok:lombok:1.18.48")
    testCompileOnly(project(":lombokplus"))
    testAnnotationProcessor("org.projectlombok:lombok:1.18.48")
    testAnnotationProcessor(project(":lombokplus"))
}
```

Lombok 在处理器路径上排在模块前，通过 ShadowClassLoader 发现 javac handler。

构建需要 JDK 25。ECJ 固定使用 Maven Central 的 `org.eclipse.jdt:ecj:3.46.100`，仅供本模块编译和测试。应用的最终产物不含 ECJ、Lombok 或 lombokplus，它们都只在编译期使用。

## OpenIDEA 配置（手写依赖方式）

在本仓库根运行 `./gradlew installEditorAgent`（需要 JDK 25）。在 OpenIDEA **Java → JVM options**（保存在本机 `.openidea/settings.toml`）把 `-javaagent:` 指向生成的代理，并用 `-Dlombokplus.sourceRoots` 告诉它你的项目源码根，再启动 Java 语言服务。

```text
-javaagent:<本仓库绝对路径>/.editor/lombokplus-agent.jar
-Dlombokplus.sourceRoots=<你的项目绝对路径>/src/main/java
```

这两项写在本机 IDE 设置里。多个源码根使用系统路径分隔符，Windows 用 `;`，Linux 和 macOS 用 `:`。保留 jdtls 默认 ECJ 模式。合并代理以 Gradle 解析出的官方 Lombok jar 为基础，把扩展类和 ECJ SPI 放进 agent，供 OSGi 内的 Lombok 发现。

合并代理只服务 OpenIDEA/jdtls。

修改 lombokplus handler 或升级 Lombok 后，先停止 OpenIDEA 的 Java 语言服务，显式运行安装任务，再启动语言服务加载新代理。Windows 上目标代理被占用时，安装会保留原文件并提示停止服务。编译器集成测试加载 `build/compiler-test-agent` 下按 SHA-256 命名的代理，`clean` 保留位于 `.editor/` 的编辑器代理。

### 编辑 lombokplus 源码

用 OpenIDEA 打开本仓库时，先重新同步 Gradle 项目。
Buildship 会从 Gradle 模型把 javac 内部包的导出写入 JRE 容器的 `add-exports` 属性，供 jdtls 的 ECJ 编译本模块源码。

## IntelliJ IDEA 配置

安装 **LombokPlus Support** 后，IDEA 可以解析 `@Pick` 和 `@Omit` 生成的访问器、构造器和 `from(...)`，并提供代码补全。插件尚未发布到 JetBrains Marketplace，构建与本地安装见 [IDEA 插件说明](idea-plugin/README.md)。Gradle 编译仍按上面的方式配置 Lombok 和 lombokplus 注解处理器。

## 已知限制

- Gradle 插件只识别 `compileOnly`、`annotationProcessor` 及各源码集对应配置中声明的 Lombok。`implementation` 声明或其他插件通过 `defaultDependencies` 添加的 Lombok 不会被识别，可能出现重复声明或版本抬升。只为 main 声明 Lombok 版本时，测试源码集使用插件默认版本。
- javac 支持源码和 class 文件来源，包括 Gradle 增量编译和测试源码集。测试使用独立的生产者、消费者编译进程检查 class 文件来源。
- ECJ 在 diet parse 返回时运行。跨文件先读取源码根下保存的 UTF-8 文件，编辑器未保存的上游改动要先保存。二进制来源通过 jdtls 的 Java 工程或独立 ECJ 的 JVM 类路径读取。独立调用时，需要把仅有 class 的依赖同时放进编译类路径和启动 JVM 的 `-cp`，使用 `org.eclipse.jdt.internal.compiler.batch.Main` 作为入口。预绑定阶段无法访问的依赖会在 `from` 处收到诊断。
- 注解用 `Type.class` 指定来源。类字面量无法携带泛型实参，字段类型引用来源自己的类型参数时会报错。ECJ 对外部库类型使用显式导入或全名，按需导入仅搜索可见的平台类型和工程源码。
- 工厂调用目标位置可以访问的来源 getter。目标支持顶层和成员类型，局部类、局部 record 会收到「暂不支持局部类型」诊断。

## 维护

| 依赖的内部接口 | 升级时重点核对 |
| --- | --- |
| javac `JavacElements.getTreeAndTopLevel`、`ClassSymbol.getEnclosedElements`、`VarSymbol` 和 `TreeMaker` | 两阶段编译、class 声明顺序、字段类型和诊断范围。 |
| javac `ScannerFactory`、`Tokens.TokenKind`、`JCCompilationUnit.endPositions`、`JCCompilationUnit.sourcefile` 和 `Position.NOPOS` | 回读别名所在的源码，检查是否为单个字符串字面量，避免 javac 的字符串折叠造成两个编译器结果不一致。检查缺少起始位置的节点能否继续处理。 |
| javac `Flags.GENERATEDCONSTR`、`Flags.RECORD` 和 `ClassSymbol.createRecordComponent` | 区分手写与生成构造器，检查 record 组件、访问器关联与规范构造器。 |
| Lombok javac `injectField`、`injectMethod`、`JavacNode.rebuild` 和 `@HandlerPriority(-1)` | 注入后普通类声明顺序、类与 record 工厂、与后续 Lombok handler 的顺序。 |
| ECJ `Parser.dietParse`、`TypeDeclaration.protoFieldDeclarations`、`recordComponents` 和 `ASTNode.IsLocalType` | 绑定前注入、跨文件类型、局部类型诊断。辅助 `parse` 固定 Java 25 与 UTF-8。 |
| JDT Java 模型与 Java 25 Class-File API | jdtls 的编辑工作副本和后台 Builder 都能读取二进制依赖，核对实际组件顺序和泛型签名。 |
| Lombok ECJ `Symbols.push("lombok.disable")` / `pop`、`HandleGetter.createGetter`、`HandleConstructor.createConstructor`、`EclipseHandlerUtil` | 辅助解析不重入 handler，签名和注入时机兼容，两编译器的诊断与生成结果一致。 |
| Lombok `ShadowClassLoader`、`lombok.core.Version`、两份 handler SPI、代理 manifest | javac 发现扩展，jdtls OSGi 加载合并代理，Windows 守护进程反复编译和清理。 |

合入后需在编辑器里重新同步 Gradle，以导入新增的 `com.sun.tools.javac.parser` 导出，避免 `JavacProjection` 标红。

`Projection.TESTED_LOMBOK_VERSION` 记录验证版本。handler 在实际编译时对版本不一致发警告，模块的 `LombokVersionTest` 会要求显式重新验证后更新版本。

1. 用 JDK 25 运行 `./gradlew test installEditorAgent`，检查 javac 和 ECJ。升级 ECJ 后同样重跑。
2. 在 OpenIDEA 里用新代理打开一个使用 `@Pick/@Omit` 的工程，确认生成的成员不标红，再试一个故意写错的字段，确认诊断圈在字符串上。
3. 通过两种编译器后，更新验证版本（`build.gradle.kts` 的 `lombokVersion`、`Projection.TESTED_LOMBOK_VERSION`、`LombokVersionTest` 和 `LombokPlusPlugin.DEFAULT_LOMBOK_VERSION`），重跑完整构建。重新生成代理后重启 OpenIDEA 的 Java 语言服务。
