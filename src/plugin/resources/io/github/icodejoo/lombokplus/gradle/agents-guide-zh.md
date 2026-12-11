由 lombokplus @VERSION@ 生成。

## 何时使用

- 从实体或已有 VO 派生 VO / DTO 时，用 `@Pick` 按白名单选择字段，或用 `@Omit` 按黑名单排除字段。
- 对外输出的 VO 优先使用 `@Pick`，显式列出允许公开的字段。`@Omit` 会自动带上来源新增且未排除的实例字段，编译器不会检查字段是否敏感。
- 使用生成的字段、访问器、构造器和 `from(...)`，不要手写这些成员。

## 写法速查

从 `io.github.icodejoo.lombokplus` 导入注解。假设 `User` 有 `id`、`username`、`password` 等字段。

```java
@Pick(from = User.class, fields = {"id", "username"})
public record UserVO() {}

@Omit(from = User.class, fields = {"password"}, alias = {"id:userId"})
public record InternalUserVO() {}
```

- `@Pick` 按 `fields` 的顺序生成字段，也可在其中写 `"id:userId"`。
- `@Omit` 的 `fields` 必填，填写要排除的原名。保留全部实例字段时用 `@Omit(from = X.class, fields = {})`。`alias` 为保留字段起别名，保留字段仍按来源声明顺序生成。
- 别名统一写 `"原名:新名"`，原名在前。新名须是合法的 Java 标识符，并遵守 record 组件命名规则。

```java
@Pick(from = Order.class, fields = {"id", "amount"})
@Pick(from = User.class, fields = {"id:userId", "username"})
public record OrderVO(String note) {}

@Pick(from = OrderVO.class, fields = {"userId:uid", "note"})
public record OrderSummary() {}
```

- 多个来源可以重复注解，也可以写容器 `@Picks({@Pick(...), @Pick(...)})` 或 `@Omits({@Omit(...), @Omit(...)})`，也支持混用 `@Pick` 与 `@Omit`。
- 只有 record 支持额外组件。生成组件排在前面，手写组件按声明顺序接在后面。
- 多级投影使用直接来源的最终字段名。`OrderSummary` 从 `OrderVO` 读取 `userId()`，将其生成为 `uid`。

## 生成的成员

- record 生成组件、访问器和规范构造器。普通 class 生成 `private final` 字段、公开 getter 和全参构造器。普通类的基本类型 `boolean` 采用 `isX()` 命名规则，其他类型采用 `getX()`。
- 两者都生成公开的静态工厂 `from(来源..., 额外组件...)`。来源参数和生成字段按注解顺序合并，额外组件参数按声明顺序放在最后。例如 `OrderVO.from(order, user, note)`。
- 任一来源为 `null` 时，工厂直接返回 `null`，各来源的访问器都不会执行。工厂只对来源参数判空。
- 工厂调用可访问的来源访问器。record 来源用 `x()`，普通类来源用默认的 `isX()` 或 `getX()`。缺少这些方法或使用了不匹配的 `@Accessors` 命名时，编译器会报错。
- 把生成的字段名和访问器名留给生成器。手写任何构造器或名为 `from` 的方法都会得到编译错误。

## 约束

- `from` 使用类字面量，例如 `User.class`。`fields` 和 `alias` 清单的每一项都必须是单个字符串字面量，不能引用常量或用 `+` 拼接。
- 最终字段名必须唯一，包括额外 record 组件。重名时为选中的来源字段设置别名，或者给额外组件改名。空 `@Pick` 会报错。
- 目标上的 `@Builder`、`@SuperBuilder`、`@Value`、`@With`、`@AllArgsConstructor`、`@NoArgsConstructor`、`@RequiredArgsConstructor` 与投影不兼容。
- `@Data`、`@ToString`、`@EqualsAndHashCode` 可用于 class 目标。各注解仍遵守自己的适用范围。
- 投影保留受支持的字段类型（例如基本类型、数组和 `List<String>`），不复制来源字段上的注解。来源字段的类型引用来源自身的类型参数时会报错。
- 在顶层或成员 class / record 上使用投影。局部类和局部 record 不受支持。
- 使用 README 所列的已验证 Lombok 版本。处理器发现版本不一致时会发出警告。

## 验证和编辑器支持

- 以构建结果为准。运行 `./gradlew compileJava` 或相关测试。编辑器标红时，继续使用生成成员，用编译结果判断是否真正出错。
- lombokplus 的编译诊断使用中文。遇到不存在或重复的字段，诊断会标出相应的字符串字面量。找不到字段时也会列出可用字段。
- IntelliJ IDEA 安装 LombokPlus Support 插件后可识别生成成员。请从 GitHub Releases 下载 zip 安装，插件尚未上架 JetBrains Marketplace。
- OpenIDEA 需要编辑器代理。Gradle 插件会尝试自动配置，首次配置后重启 Java 语言服务。
- 完整规则、Gradle 用法和编辑器配置见 [项目 README](https://github.com/icodejoo/lombokplus)。

本区块由插件生成，请勿手改区块内内容。自定义说明请写在区块外。
