package io.github.icodejoo.lombokplus;

import java.io.DataInputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.*;

/** 使用真实 javac 与搭载合并代理的 ECJ 编译并运行样例。 */
class CompilerIntegrationTest {
    /** 投影注解的导入，供负向样例共用。 */
    private static final String ANNOTATIONS = "import io.github.icodejoo.lombokplus.*;\n";
    /** 主样例来源类型。 */
    private static final String SOURCE_FILE = "model/Origin.java";
    /** 负向样例所在文件。 */
    private static final String NEGATIVE_FILE = "Broken.java";
    /** 与 jdtls 共用的跨文件投影夹具。 */
    private static final String FIXTURES = "/projection-fixtures/projection/";
    /** 用户的第一层投影文件。 */
    private static final String USER_VO = "UserVO.java";
    /** 用户的第二层投影文件。 */
    private static final String USER_VO_2 = "UserVO2.java";
    /** 共用的用户来源文件。 */
    private static final String USER_SOURCE = "User.java";
    /** 别名夹具的生产者，可在同批编译或独立编译中使用。 */
    private static final String[] ALIAS_SOURCES = {USER_SOURCE, "AliasOrderVO.java", "AliasUserVO.java"};
    /** 检查别名投影的消费者源码。 */
    private static final String ALIAS_CHECKS_FILE = "AliasChecks.java";
    /** 检查别名投影的运行入口。 */
    private static final String ALIAS_CHECKS_CLASS = "projection.AliasChecks";
    /** 类文件输出目录。 */
    private static final String CLASSES = "classes";
    /** 负向样例共用的来源，字段顺序也是未知字段诊断的一部分。 */
    private static final String BAD_CASE_PREFIX = ANNOTATIONS + "record Model(int id, String accessToken) {}\n";
    /** 负向样例中共用的目标声明后缀。 */
    private static final String BROKEN_RECORD = ") record Broken() {}";
    /** 负向样例中带引号的字段字面量，同时用于断言范围。 */
    private static final String ID_LITERAL = "\"id\"";
    /** 负向样例中的空字段清单。 */
    private static final String EMPTY_ARRAY = "{}";
    /** 编译样例中复用的别名声明。 */
    private static final String USER_ID_ALIAS = "id:userId";
    /** 给高负载机器上的独立编译器 JVM 留出启动和编译时间，避免偶发超时。 */
    private static final long COMPILER_TIMEOUT_SECONDS = 120;
    /** 样例项目根目录的隔离副本。 */
    @TempDir
    Path root;

    /** 需要验证的两种编译器。 */
    enum Backend {
        /** Gradle 的实际编译链路。 */
        JAVAC,
        /** 编辑器的实际 AST 处理链路。 */
        ECJ
    }

    /** 一个需要写入源码目录的样例文件。 */
    private record Source(String name, String code) {}

    /** 一条负向样例及其诊断所在的源码片段。 */
    private record BadCase(String name, String code, String message, String fragment, boolean last) {
        /** 参数化测试显示用例名称。 */
        @Override public String toString() { return name; }
    }

    /** 缩减到位置和文案的编译错误。 */
    private record Problem(long line, long column, long width, String message) {}

    /** 编译退出状态、诊断和便于排查的原始输出。 */
    private record Compilation(boolean success, List<Problem> errors, String details) {}

    /** 覆盖两个文件顺序以及两种处理器。 */
    static Stream<Arguments> compilerOrders() {
        return Arrays.stream(Backend.values()).flatMap(compiler ->
                Stream.of(false, true).map(reverse -> Arguments.of(compiler, reverse)));
    }

    /** 校验类、record、泛型、Lombok getter、顺序、静态过滤和工厂返回值。 */
    @ParameterizedTest
    @MethodSource("compilerOrders")
    void compilesAndRunsSingleSource(Backend compiler, boolean reverse) throws Exception {
        var sources = new ArrayList<>(List.of(
                new Source(SOURCE_FILE, """
                        package model;
                        import java.util.List;
                        import lombok.Data;
                        @Data
                        public class Origin {
                            static final String STATIC = "static";
                            private long id;
                            private boolean isActive;
                            @Deprecated private List<? extends Number> numbers;
                            private boolean[] flags;
                            private Boolean optional;
                            private String passwordHash;
                        }
                        """),
                new Source("view/Account.java", """
                        package view;
                        import model.Origin;
                        import io.github.icodejoo.lombokplus.Pick;
                        @Pick(from = Origin.class, fields = {"numbers", "id", "isActive"})
                        public record Account() {}
                        """),
                new Source("view/Details.java", """
                        package view;
                        import model.Origin;
                        import io.github.icodejoo.lombokplus.Omit;
                        @Omit(from = Origin.class, fields = "passwordHash")
                        public class Details {}
                        """),
                new Source("view/Empty.java", """
                        package view;
                        import io.github.icodejoo.lombokplus.Omit;
                        record Only(int id) {}
                        @Omit(from = Only.class, fields = "id")
                        public record Empty() {}
                        """),
                new Source("view/Run.java", """
                        package view;
                        import java.util.Arrays;
                        import java.util.List;
                        import model.Origin;
                        public class Run {
                            public static void check() throws Exception {
                                var origin = new Origin();
                                origin.setId(42L);
                                origin.setActive(true);
                                origin.setNumbers(List.of(7));
                                origin.setFlags(new boolean[] {true});
                                origin.setOptional(false);
                                var vo = Account.from(origin);
                                if (!vo.equals(new Account(List.of(7), 42L, true))) throw new AssertionError(vo);
                                var record = Account.class.getRecordComponents();
                                if (!Arrays.stream(record).map(c -> c.getName()).toList().equals(List.of("numbers", "id", "isActive")))
                                    throw new AssertionError("组件顺序");
                                if (!record[0].getGenericType().getTypeName().equals("java.util.List<? extends java.lang.Number>"))
                                    throw new AssertionError("泛型");
                                if (Account.class.getDeclaredField("numbers").isAnnotationPresent(Deprecated.class))
                                    throw new AssertionError("来源注解残留");
                                var detail = Details.from(origin);
                                if (!detail.getNumbers().equals(List.of(7)) || detail.getId() != 42L || !detail.isActive()
                                        || !detail.getFlags()[0] || detail.getOptional()) throw new AssertionError("类工厂");
                                var manual = new Details(99L, false, List.of(5), new boolean[] {false}, true);
                                if (manual.getId() != 99L || manual.isActive() || !manual.getOptional())
                                    throw new AssertionError("构造器顺序");
                                var modifiers = Details.class.getDeclaredField("flags").getModifiers();
                                if (!java.lang.reflect.Modifier.isPrivate(modifiers) || !java.lang.reflect.Modifier.isFinal(modifiers))
                                    throw new AssertionError("字段修饰符");
                                if (Details.class.getDeclaredFields().length != 5) throw new AssertionError("过滤字段");
                                if (!new Empty().equals(Empty.from(new Only(7)))) throw new AssertionError("空结果");
                                if (Account.from(null) != null || Details.from(null) != null || Empty.from(null) != null)
                                    throw new AssertionError("工厂判空");
                            }
                        }
                        """)));
        if (reverse) Collections.reverse(sources);
        run(compiler, sources, "view.Run");
    }

    /** 验证重复与混合注解、显式容器、record 来源、顺序和多参数判空。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void compilesAndRunsMultipleSources(Backend compiler) throws Exception {
        run(compiler, List.of(new Source("Combo.java", ANNOTATIONS + """
                record Order(int number, long ignored) {}
                record Owner(String name, String apiToken) {}
                record Shop(boolean open) {}
                class Guard {
                    int count;
                    public int getCount() { throw new AssertionError("判空前取值"); }
                }
                @Pick(from = Order.class, fields = "number")
                @Omit(from = Owner.class, fields = "apiToken")
                @Pick(from = Shop.class, fields = "open")
                public record Combo() {
                    public static void check() {
                        var order = new Order(3, 7L);
                        var owner = new Owner("alice", "测试值");
                        var shop = new Shop(true);
                        if (!new Combo(3, "alice", true).equals(from(order, owner, shop))) throw new AssertionError();
                        if (from(null, owner, shop) != null || from(order, null, shop) != null
                                || from(order, owner, null) != null) throw new AssertionError();
                        if (!new Wrapped(true, 3).equals(Wrapped.from(shop, order))) throw new AssertionError();
                        if (NullGuard.from(new Guard(), null) != null) throw new AssertionError();
                    }
                }
                @Picks({@Pick(from = Shop.class, fields = "open"), @Pick(from = Order.class, fields = "number")})
                record Wrapped() {}
                @Pick(from = Guard.class, fields = "count")
                @Omit(from = Shop.class, fields = {})
                record NullGuard() {}
                """)), "Combo");
    }

    /** 三层投影分别按来源优先和目标优先编译，并运行与 jdtls 共用的夹具。 */
    @ParameterizedTest
    @MethodSource("compilerOrders")
    void projectsAcrossFourTypesInEitherOrder(Backend compiler, boolean reverse) throws Exception {
        var sources = new ArrayList<>(fixtures(USER_SOURCE, USER_VO, USER_VO_2, "UserVO3.java", "ProjectionChecks.java"));
        if (reverse) Collections.reverse(sources);
        run(compiler, sources, "projection.ProjectionChecks");
    }

    /** 同批编译跨文件的 Pick 与 Omit 别名，反转顺序后仍须得到相同的成员和取值。 */
    @ParameterizedTest
    @MethodSource("compilerOrders")
    void projectsAliasesAcrossSourceFiles(Backend compiler, boolean reverse) throws Exception {
        var sources = new ArrayList<>(fixtures(ALIAS_SOURCES));
        sources.addAll(fixtures(ALIAS_CHECKS_FILE));
        if (reverse) Collections.reverse(sources);
        run(compiler, sources, ALIAS_CHECKS_CLASS);
    }

    /** 二次编译只提供已生成的 class 文件，record 和普通类的最终字段都应可再次起别名。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void projectsAliasesFromCompiledClasses(Backend compiler) throws Exception {
        var sources = Files.createDirectories(root.resolve("src/main/java"));
        var classes = Files.createDirectory(root.resolve("main-classes"));
        var files = writeSources(sources, fixtures(ALIAS_SOURCES));
        var built = compiler == Backend.JAVAC ? javac(files, classes, compilerPath(null))
                : ecj(files, classes, compilerPath(null), sources, null);
        assertTrue(built.success(), built.details());
        run(compiler, fixtures(ALIAS_CHECKS_FILE), ALIAS_CHECKS_CLASS, classes);
    }

    /** 两种编译器都应先解码源码里的 Unicode 转义，再以解码后的名称生成成员。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void decodesUnicodeEscapesInAliases(Backend compiler) throws Exception {
        run(compiler, List.of(new Source("EscapedAlias.java", ANNOTATIONS + """
                record Model(int id) {}
                @Pick(from=Model.class, fields="%1$s")
                record Picked() {}
                @Omit(from=Model.class, fields={}, alias="%1$s")
                public record EscapedAlias() {
                    public static void check() {
                        var source = new Model(7);
                        if (Picked.from(source).userId() != source.id() || from(source).userId() != source.id()) {
                            throw new AssertionError("Unicode 别名取值错误");
                        }
                    }
                }
                """.formatted("id:user\\u0049d"))), "EscapedAlias");
    }

    /** 展开两个容器后，普通类和 record 都应按最终的字段名生成成员并按来源原名取值。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void projectsAliasesInContainers(Backend compiler) throws Exception {
        run(compiler, List.of(new Source("ContainerAliases.java", ANNOTATIONS + """
                record Model(int id, String name) {}
                record Other(int id) {}
                @Picks({@Pick(from=Model.class, fields="%s"), @Pick(from=Other.class, fields="id:otherId")})
                class Picked {}
                @Omits({@Omit(from=Model.class, fields="name", alias="id:ownerId"),
                        @Omit(from=Other.class, fields={}, alias="id:relatedId")})
                record Omitted() {}
                public class ContainerAliases {
                    public static void check() {
                        var model = new Model(7, "source");
                        var other = new Other(11);
                        var picked = Picked.from(model, other);
                        var names = java.util.Arrays.stream(Picked.class.getDeclaredFields())
                                .map(java.lang.reflect.Field::getName).collect(java.util.stream.Collectors.toSet());
                        if (!names.equals(java.util.Set.of("userId", "otherId"))
                                || picked.getUserId() != model.id() || picked.getOtherId() != other.id()) {
                            throw new AssertionError("Picks 容器的普通类字段、访问器或取值错误");
                        }
                        var omitted = Omitted.from(model, other);
                        if (!omitted.equals(new Omitted(model.id(), other.id()))
                                || omitted.ownerId() != model.id() || omitted.relatedId() != other.id()) {
                            throw new AssertionError("Omits 容器的 record 组件或取值错误");
                        }
                    }
                }
                """.formatted(USER_ID_ALIAS))), "ContainerAliases");
    }

    /** javac 注解中的别名字面量没有起始位置时，仍应生成可用的工厂与访问器。 */
    @Test
    void acceptsAliasWithoutJavacSourcePosition() throws Exception {
        var files = writeSources(root, List.of(new Source("PositionlessAlias.java", ANNOTATIONS + """
                record Model(int id) {}
                @Pick(from=Model.class, fields="%s")
                record PositionlessAlias() {
                    static int read(Model source) { return from(source).userId(); }
                }
                """.formatted(USER_ID_ALIAS))));
        var classes = Files.createDirectory(root.resolve(CLASSES));
        var result = javac(files, classes, compilerPath(null), List.of(
                "--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
                "-D" + JavacTestCompiler.NO_LITERAL_POSITION + '=' + USER_ID_ALIAS));
        assertTrue(result.success(), result.details());
    }

    /** 额外组件保留所有适用位置的注解、基本类型与手写成员。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void preservesExtraComponentAnnotationsAndMembers(Backend compiler) throws Exception {
        run(compiler, List.of(new Source("Annotated.java", ANNOTATIONS + """
                import java.lang.annotation.*;
                @Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
                @Retention(RetentionPolicy.RUNTIME)
                @interface JsonProperty { String value(); }
                @Target(ElementType.TYPE_USE)
                @Retention(RetentionPolicy.RUNTIME)
                @interface Mark {}
                @Target(ElementType.RECORD_COMPONENT)
                @Retention(RetentionPolicy.RUNTIME)
                @interface ComponentOnly {}
                record Left(@JsonProperty("origin") int aa) {}
                record Right(long bb) {}
                @Pick(from = Left.class, fields = "aa")
                @Omit(from = Right.class, fields = {})
                public record Annotated(@ComponentOnly @JsonProperty("secret-label") int secret,
                                        @Mark String source1, int value0) {
                    static final int CONSTANT = 37;
                    static int twice() { return CONSTANT * 2; }
                    int sum() { return secret + value0; }

                    public static void check() throws Exception {
                        var value = from(new Left(3), new Right(4), 5, "six", 7);
                        if (!new Annotated(3, 4, 5, "six", 7).equals(value) || value.sum() != 12 || twice() != 74)
                            throw new AssertionError("参数顺序或手写成员");
                        var components = Annotated.class.getRecordComponents();
                        if (!java.util.Arrays.stream(components).map(c -> c.getName()).toList()
                                .equals(java.util.List.of("aa", "bb", "secret", "source1", "value0")))
                            throw new AssertionError("组件顺序");
                        var ctor = Annotated.class.getConstructor(int.class, long.class, int.class, String.class, int.class);
                        if (!components[2].isAnnotationPresent(ComponentOnly.class)
                                || !components[3].getAnnotatedType().isAnnotationPresent(Mark.class)
                                || !ctor.getAnnotatedParameterTypes()[3].isAnnotationPresent(Mark.class))
                            throw new AssertionError("丢失组件或类型注解");
                        for (var site : java.util.List.of(components[2], Annotated.class.getDeclaredField("secret"),
                                Annotated.class.getMethod("secret"), ctor.getParameters()[2])) {
                            if (!site.getAnnotation(JsonProperty.class).value().equals("secret-label"))
                                throw new AssertionError("丢失声明注解");
                        }
                        if (components[0].isAnnotationPresent(JsonProperty.class))
                            throw new AssertionError("复制了来源注解");
                        if (from(null, new Right(4), 5, null, 7) != null || from(new Left(3), null, 5, null, 7) != null)
                            throw new AssertionError("多来源判空");
                    }
                }
                """)), "Annotated");
    }

    /** 同一 javac AST 内翻转声明顺序，确实经过已注入和未注入两种来源树。 */
    @ParameterizedTest
    @MethodSource("compilerOrders")
    void resolvesBeforeAndAfterSourceMutation(Backend compiler, boolean reverse) throws Exception {
        var declarations = new ArrayList<>(List.of(
                "record Seed(long id) {}",
                "@Pick(from=Seed.class, fields=\"id\") record First(String title) {}",
                "@Omit(from=First.class, fields={}) record Second(int count) {}"));
        if (reverse) Collections.reverse(declarations);
        String code = ANNOTATIONS + String.join("\n", declarations) + """

                public class OrderedChain {
                    public static void check() {
                        var first = First.from(new Seed(7L), "title");
                        var second = Second.from(first, 3);
                        if (!new Second(7L, "title", 3).equals(second)) throw new AssertionError(second);
                    }
                }
                """;
        run(compiler, List.of(new Source("OrderedChain.java", code)), "OrderedChain");
    }

    /** 泛型额外组件保留边界，数组附加参数不改变原 record 的可变参数构造器。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void supportsGenericAndVarargsComponents(Backend compiler) throws Exception {
        run(compiler, List.of(new Source("GenericView.java", ANNOTATIONS + """
                record Original(long id) {}
                @Pick(from=Original.class, fields="id")
                public record GenericView<T extends Number>(T value, String... notes) {
                    public static void check() throws Exception {
                        GenericView<Long> view = from(new Original(7L), 12L, new String[] {"one", "two"});
                        Long value = view.value();
                        var manual = new GenericView<>(7L, 12L, "one", "two");
                        if (view.id() != 7L || value != 12L || !java.util.Arrays.equals(view.notes(), manual.notes())
                                || !GenericView.class.getConstructor(long.class, Number.class, String[].class).isVarArgs())
                            throw new AssertionError("泛型或可变参数");
                    }
                }
                """)), "GenericView");
    }

    /** 验证类投影的布尔和普通 getter、容器与重复注解可作为多级来源。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void mergesProjectedClassAndRecordSources(Backend compiler) throws Exception {
        run(compiler, List.of(new Source("Combined.java", ANNOTATIONS + """
                record Item(String title, boolean enabled) {}
                record Numbered(int code) {}
                record Region(String region) {}
                @Picks({@Pick(from=Item.class, fields={"enabled","title"}), @Pick(from=Numbered.class, fields="code")})
                class First {
                    int rank = 6;
                    public int getRank() { return rank; }
                }
                @Omits({@Omit(from=First.class, fields="code"), @Omit(from=Numbered.class, fields={})})
                record Second(int revision) {}
                @Pick(from=Second.class, fields={"title","enabled","revision"})
                @Pick(from=Region.class, fields="region")
                public record Combined(String label) {
                    public static void check() {
                        var original = new Item("a", true);
                        var number = new Numbered(3);
                        var first = First.from(original, number);
                        var second = Second.from(first, number, 4);
                        if (!new Second(true, "a", 6, 3, 4).equals(second)
                                || !new Combined("a", true, 4, "b", "c").equals(from(second, new Region("b"), "c")))
                            throw new AssertionError("来源访问器、字段顺序或多来源");
                    }
                }
                """)), "Combined");
    }

    /** 既报告来源自身的字面量错误，也仅在各下游的直接来源处报告一次。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void reportsOnlyOneErrorPerInvalidSourceEdge(Backend compiler) throws Exception {
        String code = ANNOTATIONS + """
                record Seed(int id) {}
                @Pick(from=Broken.class, fields="never") record Next() {}
                @Pick(from=Next.class, fields="never") record Last() {}
                @Pick(from=Seed.class, fields="absent") record Broken(Integer extra) {}
                """;
        var result = compile(compiler, List.of(new Source(NEGATIVE_FILE, code)));
        assertFalse(result.success(), result.details());
        assertEquals(3, result.errors().size(), result.details());
        assertProblem(result, code, 3, "Broken.class", "来源 Broken 的投影声明有错误");
        assertProblem(result, code, 4, "Next.class", "来源 Next 的投影声明有错误");
        assertProblem(result, code, 5, "\"absent\"", "中没有实例字段");
    }

    /** 自引用与相互引用报出环路径，非环成员只得到直接来源错误。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void diagnosesProjectionCycles(Backend compiler) throws Exception {
        String code = ANNOTATIONS + """
                @Pick(from=Self.class, fields="id") record Self(int id) {}
                @Pick(from=B.class, fields="id") record A(int id) {}
                @Omit(from=A.class, fields={}) record B() {}
                @Pick(from=A.class, fields="id") record Outside() {}
                """;
        var result = compile(compiler, List.of(new Source(NEGATIVE_FILE, code)));
        assertFalse(result.success(), result.details());
        assertEquals(4, result.errors().size(), result.details());
        assertProblem(result, code, 2, "Self.class", "Self → Self");
        assertProblem(result, code, 3, "B.class", "A → B → A");
        assertProblem(result, code, 4, "A.class", "B → A → B");
        assertProblem(result, code, 5, "A.class", "来源 A 的投影声明有错误");
    }

    /** 在模拟主源码集的独立 JVM 中生成 VO，测试源码集只从 classpath 读取它。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void projectsFromCompiledMainSourceSet(Backend compiler) throws Exception {
        var sources = Files.createDirectories(root.resolve("src/main/java"));
        var classes = Files.createDirectory(root.resolve("main-classes"));
        var files = writeSources(sources, fixtures(USER_SOURCE, USER_VO));
        var built = compiler == Backend.JAVAC ? javac(files, classes, compilerPath(null))
                : ecj(files, classes, compilerPath(null), sources, null);
        assertTrue(built.success(), built.details());
        run(compiler, List.of(new Source("projection/TestView.java", """
                package projection;
                import io.github.icodejoo.lombokplus.*;
                @Pick(from=UserVO.class, fields={"sex","id"}) record Reordered() {}
                @Omit(from=UserVO.class, fields={"username"})
                public record TestView(int grade) {
                    public static void check() {
                        var input = UserVO.from(new User(7L, "name"), 2);
                        if (!new TestView(7L, 2, 3).equals(from(input, 3))
                                || !new Reordered(2, 7L).equals(Reordered.from(input)))
                            throw new AssertionError("二进制 record 的组件顺序");
                    }
                }
                """)), "projection.TestView", classes);
    }

    /** 从 Gradle 测试资源读取与语言服务验证共享的源码。 */
    private static List<Source> fixtures(String... filenames) throws Exception {
        var sources = new ArrayList<Source>();
        for (String filename : filenames) {
            try (var input = CompilerIntegrationTest.class.getResourceAsStream(FIXTURES + filename)) {
                assertNotNull(input, filename);
                sources.add(new Source("projection/" + filename, new String(input.readAllBytes(), StandardCharsets.UTF_8)));
            }
        }
        return sources;
    }

    /** 检查一条诊断的行号、列号、范围和文案。 */
    private static void assertProblem(Compilation result, String source, int line, String fragment, String message) {
        String text = source.lines().skip(line - 1).findFirst().orElseThrow();
        int column = text.indexOf(fragment) + 1;
        assertTrue(column > 0, text);
        assertTrue(result.errors().stream().anyMatch(error -> error.line() == line && error.column() == column
                && error.width() == fragment.length() && error.message().contains(message)), result.details());
    }

    /** 从跨文件成员类型和按需导入的源码类型生成多来源普通类。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void compilesRepeatedOmitFromImportedSources(Backend compiler) throws Exception {
        run(compiler, List.of(
                new Source("view/Merged.java", """
                        package view;
                        import io.github.icodejoo.lombokplus.Omit;
                        import left.Outer.Entry;
                        import right.*;
                        @Omit(from = Entry.class, fields = {})
                        @Omit(from = Bucket.class, fields = "hash")
                        public class Merged {
                            public static void check() {
                                var data = Merged.from(new Entry(4), new Bucket(java.util.List.of("sample"), 6L));
                                if (data.getCode() != 4 || !data.getLabels().equals(java.util.List.of("sample")))
                                    throw new AssertionError("来源顺序或泛型");
                            }
                        }
                        """),
                new Source("left/Outer.java", """
                        package left;
                        public class Outer {
                            public record Entry(int code) {}
                        }
                        """),
                new Source("right/Bucket.java", """
                        package right;
                        import java.util.*;
                        public record Bucket(List<String> labels, long hash) {}
                        """)), "view.Merged");
    }

    /** 在单独编译的 classpath 上检查顺序、类型、过滤和工厂值。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void projectsFromBinaryClasspath(Backend compiler) throws Exception {
        var binary = compileBinary();
        run(compiler, List.of(new Source("view/Result.java", """
                package view;
                import io.github.icodejoo.lombokplus.*;
                import model.BinaryOrigin;
                @Pick(from=BinaryOrigin.class, fields={"tail", "aaa", "zzz"})
                record Picked() {}
                @Omit(from=BinaryOrigin.class, fields={"pwd", "metadata"})
                record Omitted() {}
                public class Result {
                    public static void check() {
                        var origin = new BinaryOrigin();
                        var pick = Picked.from(origin);
                        var omit = Omitted.from(origin);
                        String pickedValue = pick.aaa().getFirst();
                        String omittedValue = omit.aaa().getFirst();
                        if (!pick.tail() || !"value".equals(pickedValue) || pick.zzz()[0] != 8
                                || omit.zzz()[0] != 8 || !pickedValue.equals(omittedValue) || !omit.tail())
                            throw new AssertionError("from 取值或类型");
                        if (!java.util.Arrays.toString(Omitted.class.getRecordComponents())
                                .equals("[int[] zzz, java.util.List aaa, boolean tail]")
                                || !java.util.Arrays.toString(Picked.class.getRecordComponents())
                                .equals("[boolean tail, java.util.List aaa, int[] zzz]"))
                            throw new AssertionError("字段声明顺序");
                    }
                }
                """)), "view.Result", binary);
    }

    /** 确认 class 文件来源的未知字段诊断按声明顺序列出可用字段。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void diagnosesBinaryClasspathFields(Backend compiler) throws Exception {
        var binary = compileBinary();
        String source = ANNOTATIONS + """
                import model.BinaryOrigin;
                @Pick(from=BinaryOrigin.class, fields="missing") record Wrong() {}
                """;
        var result = compile(compiler, List.of(new Source(NEGATIVE_FILE, source)), binary);
        assertFalse(result.success(), result.details());
        assertEquals(1, result.errors().size(), result.details());
        assertTrue(result.errors().getFirst().message().contains("可用字段 [zzz, aaa, tail, pwd, metadata]"), result.details());
    }

    /** 独立 ECJ 的编译类路径和 JVM 类路径分离时，诊断指向不可读的来源。 */
    @ParameterizedTest
    @EnumSource(value = Backend.class, names = "ECJ")
    void diagnosesUnavailableEcjBinaryBinding(Backend compiler) throws Exception {
        String source = ANNOTATIONS + """
                import model.BinaryOrigin;
                @Pick(from=BinaryOrigin.class, fields="aaa") record Broken() {}
                """;
        var result = compile(compiler, List.of(new Source(NEGATIVE_FILE, source)), compileBinary(), false);
        assertFalse(result.success(), result.details());
        assertEquals(1, result.errors().size(), result.details());
        var error = result.errors().getFirst();
        assertTrue(error.message().contains("ECJ 找不到来源源码或可读取的 class 文件"), result.details());
        assertEquals(3, error.line(), result.details());
        assertEquals("@Pick(from=".length() + 1, error.column(), result.details());
        assertEquals("BinaryOrigin.class".length(), error.width(), result.details());
    }

    /** 用独立的 javax.tools 进程编译来源，源码不加入消费编译的搜索路径。 */
    private Path compileBinary() throws Exception {
        var sources = Files.createDirectory(root.resolve("producer"));
        var classes = Files.createDirectory(root.resolve("producer-classes"));
        var files = writeSources(sources, List.of(new Source("model/BinaryOrigin.java", """
                package model;
                public class BinaryOrigin {
                    private int[] zzz = {8};
                    private java.util.List<String> aaa = java.util.List.of("value");
                    private boolean tail = true;
                    private String pwd;
                    private String metadata;
                    private static int ignored;
                    public int[] getZzz() { return zzz; }
                    public java.util.List<String> getAaa() { return aaa; }
                    public boolean isTail() { return tail; }
                    public String getPwd() { return pwd; }
                    public String getMetadata() { return metadata; }
                }
                """)));
        var result = javac(files, classes, compilerPath(null));
        assertTrue(result.success(), result.details());
        return classes;
    }

    /** 检查普通类字段的反射声明顺序与 Lombok 的 toString 顺序。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void keepsClassFieldAndToStringOrder(Backend compiler) throws Exception {
        run(compiler, List.of(new Source("Ordered.java", ANNOTATIONS + """
                record Model(int z, int a, int m) {}
                @lombok.Data
                @Pick(from=Model.class, fields={"m", "z", "a"})
                class Picked {}
                @lombok.ToString
                @Omit(from=Model.class, fields={})
                class Omitted {}
                public class Ordered {
                    public static void check() {
                        var model = new Model(1, 2, 3);
                        checkOrder(Picked.from(model), java.util.List.of("m", "z", "a"), "Picked(m=3, z=1, a=2)");
                        checkOrder(Omitted.from(model), java.util.List.of("z", "a", "m"), "Omitted(z=1, a=2, m=3)");
                    }
                    private static void checkOrder(Object value, java.util.List<String> expected, String display) {
                        var fields = java.util.Arrays.stream(value.getClass().getDeclaredFields())
                                .map(java.lang.reflect.Field::getName).toList();
                        if (!fields.equals(expected) || !value.toString().equals(display))
                            throw new AssertionError(fields + " " + value);
                    }
                }
                """)), "Ordered");
    }

    /** 空排除清单会生成包括 password 在内的所有实例字段，工厂从来源传递对应的值。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void projectsAllFieldsWithEmptyOmit(Backend compiler) throws Exception {
        run(compiler, List.of(new Source("Ordinary.java", ANNOTATIONS + """
                record Model(String bypass, String compass, char[][] matrix, String password) {}
                @Omit(from=Model.class, fields={})
                public record Ordinary() {
                    public static void check() {
                        String expectedPassword = "example";
                        var view = from(new Model("a", "b", new char[][] {{'c'}}, expectedPassword));
                        if (!view.bypass().equals("a") || !view.compass().equals("b") || view.matrix()[0][0] != 'c')
                            throw new AssertionError();
                        if (!expectedPassword.equals(view.password()))
                            throw new AssertionError("空排除清单应保留 password 组件及其值");
                    }
                }
                """)), "Ordinary");
    }

    /** 在不支持的 Lombok 注解处标出兼容性诊断。 */
    @ParameterizedTest(name = "{0} {1} {2}")
    @MethodSource("incompatibleAnnotations")
    void rejectsLombokAnnotationCombinations(Backend compiler, String annotation, String target) throws Exception {
        String name = annotation.substring(annotation.lastIndexOf('.') + 1);
        String source = ANNOTATIONS + "import " + annotation + ";\nrecord Model(int id) {}\n"
                + "@Pick(from=Model.class, fields=\"id\")\n@" + name + "\n" + target;
        var result = compile(compiler, List.of(new Source(NEGATIVE_FILE, source)));
        assertFalse(result.success(), result.details());
        Problem error = result.errors().stream().filter(item -> item.message().contains("暂不支持与 @" + name + " 同用"))
                .findFirst().orElseThrow(() -> new AssertionError(result.details()));
        assertEquals(5, error.line(), result.details());
        assertEquals(1, error.column(), result.details());
        assertEquals(name.length() + 1, error.width(), result.details());
    }

    /** 列出尚未支持的类和 record 注解组合。 */
    static Stream<Arguments> incompatibleAnnotations() {
        return Arrays.stream(Backend.values()).flatMap(compiler -> Stream.concat(
                Stream.of("lombok.Builder", "lombok.experimental.SuperBuilder", "lombok.Value", "lombok.With",
                                "lombok.AllArgsConstructor", "lombok.NoArgsConstructor", "lombok.RequiredArgsConstructor")
                        .map(name -> Arguments.of(compiler, name, "class Broken {}")),
                Stream.of("lombok.Builder", "lombok.With")
                        .map(name -> Arguments.of(compiler, name, "record Broken() {}"))));
    }

    /** 局部类和 record 有一致诊断，处理器没有空指针异常。 */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void diagnosesLocalTargets(Backend compiler) throws Exception {
        var result = compile(compiler, List.of(new Source(NEGATIVE_FILE, ANNOTATIONS + """
                record Model(int id) {}
                class Host {
                    void run() {
                        @Pick(from=Model.class, fields="id") record LocalRecord() {}
                        @Omit(from=Model.class, fields={}) class LocalClass {}
                    }
                }
                """)));
        assertFalse(result.success(), result.details());
        assertEquals(2, result.errors().size(), result.details());
        assertTrue(result.errors().stream().allMatch(error -> error.message().contains("暂不支持局部类型")), result.details());
        assertFalse(result.details().contains("NullPointerException"), result.details());
    }

    /** 每种编译器报告相同语义并标记出错字符串或清单。 */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("invalidSources")
    void reportsPreciseErrors(Backend compiler, BadCase sample) throws Exception {
        var error = compileBadCase(compiler, sample);
        assertTrue(error.message().contains(sample.message()), error.message());
    }

    /** 两个编译器必须用完全一致的别名诊断，圈出的范围包含整个字符串及引号。 */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("invalidAliases")
    void reportsPreciseAliasErrors(Backend compiler, BadCase sample) throws Exception {
        assertEquals(sample.message(), compileBadCase(compiler, sample).message());
    }

    /** 编译一条必须失败的样例，并验证唯一诊断的起点和长度。 */
    private Problem compileBadCase(Backend compiler, BadCase sample) throws Exception {
        String source = BAD_CASE_PREFIX + sample.code();
        var result = compile(compiler, List.of(new Source(NEGATIVE_FILE, source)));
        assertFalse(result.success(), result.details());
        assertEquals(1, result.errors().size(), result.details());
        Problem error = result.errors().getFirst();
        int offset = sample.last() ? source.lastIndexOf(sample.fragment())
                : source.indexOf(sample.fragment(), BAD_CASE_PREFIX.length());
        assertTrue(offset >= 0, source);
        long line = source.substring(0, offset).chars().filter(c -> c == '\n').count() + 1;
        long column = offset - source.lastIndexOf('\n', offset);
        assertEquals(line, error.line(), result.details());
        assertEquals(column, error.column(), result.details());
        assertEquals(sample.fragment().length(), error.width(), result.details());
        return error;
    }

    /** 验证别名语法、来源有效字段和冲突优先级。 */
    static Stream<Arguments> invalidAliases() {
        String pick = "@Pick： ";
        String omit = "@Omit： ";
        String format = "别名必须使用「原名:新名」格式，只能有一个冒号且两侧不能为空";
        String identifier = "」必须是合法的 Java 标识符，不能是关键字或保留字";
        String duplicate = "重复字段「id」";
        String pickFields = "@Pick(from=Model.class, fields=";
        String omitFields = "@Omit(from=Model.class, fields=";
        String userId = '"' + USER_ID_ALIAS + '"';
        String uid = "\"id:uid\"";
        String missingAlias = "\"id: \"";
        String excludedField = "\"accessToken\"";
        String aliasArgument = ", alias=";
        String omitAlias = omitFields + excludedField + aliasArgument;
        String unknown = "，可用字段 [id, accessToken]";
        String collision = "来源之间有重名字段「userId」，请重命名或用 fields 只保留其一";
        String otherPick = "@Pick(from=Other.class, fields=\"userId\")";
        String otherOmitFields = "@Omit(from=Other.class, fields=" + EMPTY_ARRAY;
        String other = "\nrecord Other(int userId) {}";
        String concatenation = "\"id:\" + \"userId\"";
        String containerRecordEnd = ")}" + BROKEN_RECORD;
        String arrayOfTwo = "{%s, %s}";
        String nextAnnotation = ")\n";
        String nextContainerEntry = ", ";
        String classTarget = pickFields + userId + ") class Broken { ";
        String handwritten = pick + "目标已有手写的同名成员「userId」或访问器「getUserId」";
        String codeAlias = "\"code:userId\"";
        var cases = List.of(
                aliasError("Pick 左侧为空", pickFields, "\":userId\"", pick + format),
                aliasError("Pick 右侧为空", pickFields, missingAlias, pick + format),
                aliasError("Pick 多冒号", pickFields, "\"id:a:b\"", pick + format),
                aliasError("Pick 关键字", pickFields, "\"id:class\"", pick + "别名「class" + identifier),
                aliasError("Pick 非法标识符", pickFields, "\"id:9id\"", pick + "别名「9id" + identifier),
                aliasError("Pick 同名", pickFields, "\"id:id\"", pick + "别名与原名「id」相同，请去掉冒号部分"),
                aliasError("Pick 拼接表达式", pickFields, concatenation, pick + "fields 必须使用字符串字面量"),
                aliasError("Pick 别名使用 Java 禁用的组件名", pickFields, "\"id:toString\"",
                        pick + "别名「toString」不能用作 record 组件名"),
                aliasError("Pick 原名区分大小写", pickFields, "\"ID:userId\"",
                        pick + "Model 中没有实例字段「ID」" + unknown),
                new BadCase("Pick 原名后重复别名", pickFields + arrayOfTwo.formatted(ID_LITERAL, userId) + BROKEN_RECORD,
                        pick + duplicate, userId, false),
                new BadCase("Pick 别名后重复原名", pickFields + arrayOfTwo.formatted(userId, ID_LITERAL) + BROKEN_RECORD,
                        pick + duplicate, ID_LITERAL, false),
                new BadCase("不同 Pick 声明重复来源字段", pickFields + ID_LITERAL + nextAnnotation + pickFields + userId + BROKEN_RECORD,
                        pick + duplicate, userId, false),
                aliasError("Omit 排除列表含冒号", omitFields, userId,
                        omit + "fields 只接受要排除的原名，请在 alias 中为保留字段指定别名"),
                aliasError("Omit 别名空字符串", omitAlias, "\"\"", omit + format),
                aliasError("Omit 别名缺冒号", omitAlias, ID_LITERAL, omit + format),
                aliasError("Omit 别名拼接表达式", omitAlias, concatenation, omit + "alias 必须使用字符串字面量"),
                aliasError("Omit 别名指向排除项", omitFields + ID_LITERAL + aliasArgument, userId,
                        omit + "alias 不能为 fields 已排除的字段「id」指定别名"),
                aliasError("Omit 别名原名不存在", omitAlias, "\"wrong:userId\"",
                        omit + "Model 中没有实例字段「wrong」" + unknown),
                new BadCase("Omit 别名重复", omitAlias + arrayOfTwo.formatted(userId, uid) + BROKEN_RECORD,
                        omit + duplicate, uid, false),
                new BadCase("Picks 容器内的别名右侧为空", "@Picks({" + otherPick + nextContainerEntry
                        + pickFields + missingAlias + containerRecordEnd + other,
                        pick + format, missingAlias, false),
                new BadCase("Omits 容器内的别名右侧为空", "@Omits({" + otherOmitFields + aliasArgument + codeAlias
                        + ')' + nextContainerEntry + omitAlias + missingAlias + containerRecordEnd + "\nrecord Other(int code) {}",
                        omit + format, missingAlias, false),
                new BadCase("Pick 别名在后仍圈别名", otherPick + "\n" + pickFields + userId + BROKEN_RECORD + other,
                        pick + collision, userId, false),
                new BadCase("Pick 别名在前仍圈别名", pickFields + userId + nextAnnotation + otherOmitFields + BROKEN_RECORD + other,
                        pick + collision, userId, false),
                new BadCase("两个 Pick 别名重名", pickFields + "{\"accessToken:userId\", " + userId + "}" + BROKEN_RECORD,
                        pick + collision, userId, false),
                new BadCase("Omit 别名与自动保留字段重名",
                        otherOmitFields + aliasArgument + codeAlias + BROKEN_RECORD + "\nrecord Other(int code, int userId) {}",
                        omit + collision, codeAlias, false),
                new BadCase("别名与手写 class 字段重名", classTarget + "int userId; }", handwritten, userId, false),
                new BadCase("别名与手写 class 方法重名", classTarget + "int userId() { return 1; } }", handwritten, userId, false),
                new BadCase("别名与手写 class 访问器重名", classTarget + "int getUserId() { return 1; } }", handwritten, userId, false),
                new BadCase("别名与手写 record 组件重名", pickFields + userId + ") record Broken(int userId) {}",
                        pick + "额外组件「userId」与来源字段重名，请改用 @Pick 的 fields 取该字段，或给额外组件改名", userId, false));
        return Arrays.stream(Backend.values()).flatMap(compiler -> cases.stream().map(sample -> Arguments.of(compiler, sample)));
    }

    /** 用同一片段生成出错字面量和预期诊断范围，避免两处拼写不一致。 */
    private static BadCase aliasError(String name, String prefix, String literal, String message) {
        return new BadCase(name, prefix + literal + BROKEN_RECORD, message, literal, false);
    }

    /** 提供每种规定的诊断以及具体应圈出的源码片段。 */
    static Stream<Arguments> invalidSources() {
        String id = ID_LITERAL;
        String absent = "\"absent\"";
        String empty = EMPTY_ARRAY;
        String badField = "目标已有手写的同名成员";
        String duplicate = "重复字段";
        List<BadCase> cases = List.of(
                new BadCase("未知白名单字段", "@Pick(from=Model.class, fields=\"absent\") record Broken() {}",
                        "可用字段 [id, accessToken]", absent, false),
                new BadCase("未知黑名单字段", "@Omit(from=Model.class, fields=\"absent\") record Broken() {}",
                        "可用字段 [id, accessToken]", absent, false),
                new BadCase("重复白名单", "@Pick(from=Model.class, fields={\"id\", \"id\"}) class Broken {}",
                        duplicate, id, true),
                new BadCase("重复黑名单", "@Omit(from=Model.class, fields={\"id\", \"id\"}) class Broken {}",
                        duplicate, id, true),
                new BadCase("空白名单", "@Pick(from=Model.class, fields={}) record Broken() {}",
                        "fields 不能为空", empty, false),
                new BadCase("已有字段", "@Pick(from=Model.class, fields=\"id\") class Broken { int id; }",
                        badField, id, false),
                new BadCase("已有访问器", "@Pick(from=Model.class, fields=\"id\") record Broken() { int id() { return 1; } }",
                        badField, id, false),
                new BadCase("额外组件重名", "@Pick(from=Model.class, fields=\"id\") record Broken(int id) {}",
                        "请改用 @Pick 的 fields 取该字段，或给额外组件改名", "int id", false),
                new BadCase("手写紧凑构造器", "@Pick(from=Model.class, fields=\"id\") record Broken(int extra) { Broken {} }",
                        "目标已有手写的构造器", "@Pick(from=Model.class, fields=\"id\")", false),
                new BadCase("手写规范构造器", "@Pick(from=Model.class, fields=\"id\") record Broken(int extra) {"
                        + " Broken(int extra) { this.extra = extra; } }",
                        "目标已有手写的构造器", "@Pick(from=Model.class, fields=\"id\")", false),
                new BadCase("手写工厂", "@Pick(from=Model.class, fields=\"id\") record Broken(int extra) {"
                        + " static Broken from(Model input) { return null; } }",
                        "目标已有手写的 from 方法", "@Pick(from=Model.class, fields=\"id\")", false),
                new BadCase("多来源字段重名", "@Pick(from=Model.class, fields=\"id\")\n"
                        + "@Omit(from=Other.class, fields={}) record Broken() {}\nrecord Other(int id) {}",
                        "重名字段", empty, false),
                new BadCase("容器内诊断", "@Picks({@Pick(from=Model.class, fields=\"absent\")}) record Broken() {}",
                        "可用字段", absent, false));
        return Arrays.stream(Backend.values()).flatMap(compiler -> cases.stream().map(sample -> Arguments.of(compiler, sample)));
    }

    /** 编译样例，并通过独立类加载器调用生成类的断言。 */
    private void run(Backend compiler, List<Source> sources, String entry) throws Exception {
        run(compiler, sources, entry, null);
    }

    /** 验证目标及二进制来源在同一个隔离运行时里的行为。 */
    private void run(Backend compiler, List<Source> sources, String entry, Path binary) throws Exception {
        var result = compile(compiler, sources, binary);
        assertTrue(result.success(), result.details());
        URL output = root.resolve(CLASSES).toUri().toURL();
        URL[] classpath = binary == null ? new URL[] {output} : new URL[] {output, binary.toUri().toURL()};
        try (var loader = new URLClassLoader(classpath, ClassLoader.getPlatformClassLoader())) {
            loader.loadClass(entry).getMethod("check").invoke(null);
        }
    }

    /** 写入物理源码并调用真实编译器。 */
    private Compilation compile(Backend compiler, List<Source> sources) throws Exception {
        return compile(compiler, sources, null);
    }

    /** 独立目标编译只从类路径读取预编译来源。 */
    private Compilation compile(Backend compiler, List<Source> sources, Path binary) throws Exception {
        return compile(compiler, sources, binary, true);
    }

    /** 按需把二进制目录同时提供给 ECJ 的预绑定 handler。 */
    private Compilation compile(Backend compiler, List<Source> sources, Path binary, boolean visibleToEcjAgent) throws Exception {
        Path sourceRoot = Files.createDirectory(root.resolve("consumer"));
        var files = writeSources(sourceRoot, sources);
        Path classes = Files.createDirectory(root.resolve(CLASSES));
        String path = compilerPath(binary);
        return compiler == Backend.JAVAC ? javac(files, classes, path)
                : ecj(files, classes, path, sourceRoot, visibleToEcjAgent ? binary : null);
    }

    /** 将每个编译阶段的输入放在独立的源码根下。 */
    private static List<Path> writeSources(Path sourceRoot, List<Source> sources) throws Exception {
        var files = new ArrayList<Path>();
        for (Source input : sources) {
            Path file = sourceRoot.resolve(input.name());
            Files.createDirectories(file.getParent());
            Files.writeString(file, input.code());
            files.add(file);
        }
        return files;
    }

    /** 保留处理器路径，并按需附加来源 class 目录。 */
    private static String compilerPath(Path binary) {
        String path = System.getProperty("lombokplus.official") + File.pathSeparator + System.getProperty("lombokplus.module");
        return binary == null ? path : path + File.pathSeparator + binary;
    }

    /** 分离 Gradle 测试类加载器，让 Lombok 从 processorpath 查找 handler。 */
    private Compilation javac(List<Path> files, Path classes, String path) throws Exception {
        return javac(files, classes, path, List.of());
    }

    /** 可为单个 javac 样例传入 JVM 参数，普通编译继续使用默认的模块访问权限。 */
    private Compilation javac(List<Path> files, Path classes, String path, List<String> jvmOptions) throws Exception {
        Path reports = root.resolve("javac-diagnostics.bin");
        var helper = JavacTestCompiler.class;
        String helperPath = Path.of(helper.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        var args = new ArrayList<>(List.of(javaExecutable(), "-Dfile.encoding=UTF-8"));
        args.addAll(jvmOptions);
        args.addAll(List.of("-classpath", helperPath, helper.getName(), path, classes.toString(), reports.toString()));
        files.forEach(file -> args.add(file.toString()));
        Path log = root.resolve("javac.log");
        assertEquals(0, execute(args, log), Files.readString(log));
        try (var input = new DataInputStream(Files.newInputStream(reports))) {
            boolean success = input.readBoolean();
            var errors = new ArrayList<Problem>();
            int count = input.readInt();
            for (int index = 0; index < count; index++) {
                errors.add(new Problem(input.readLong(), input.readLong(), input.readLong(), input.readUTF()));
            }
            return new Compilation(success, errors, input.readUTF());
        }
    }

    /** 用 Gradle 给测试任务选择的 JDK 启动编译器。 */
    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    /** 等待独立编译器进程并保留输出。 */
    private static int execute(List<String> args, Path output) throws Exception {
        var process = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        if (!process.waitFor(COMPILER_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("编译超时");
        }
        return process.exitValue();
    }

    /** 在独立 JVM 中让 ECJ 使用合并版代理，以批处理 caret 验证诊断范围。 */
    private Compilation ecj(List<Path> files, Path classes, String path, Path sourceRoot, Path runtimeBinary) throws Exception {
        var args = new ArrayList<>(List.of(
                javaExecutable(),
                "-Dfile.encoding=UTF-8",
                "-javaagent:" + System.getProperty("lombokplus.editor") + "=ECJ",
                "-Dlombokplus.sourceRoots=" + sourceRoot));
        String compiler = System.getProperty("lombokplus.ecj");
        if (runtimeBinary == null) {
            args.addAll(List.of("-jar", compiler));
        } else {
            args.addAll(List.of("-cp", compiler + File.pathSeparator + runtimeBinary, "org.eclipse.jdt.internal.compiler.batch.Main"));
        }
        args.addAll(List.of("--release", "25", "-proc:none", "-classpath", path, "-d", classes.toString()));
        files.forEach(file -> args.add(file.toString()));
        Path output = root.resolve("ecj.log");
        int exit = execute(args, output);
        String log = Files.readString(output);
        var errors = new ArrayList<Problem>();
        var matcher = Pattern.compile("(?m)^\\d+\\. ERROR in .+ \\(at line (\\d+)\\)\\R\\t.*\\R\\t( *)(\\^+)\\R([^\\r\\n]+)")
                .matcher(log);
        while (matcher.find()) {
            errors.add(new Problem(Long.parseLong(matcher.group(1)), matcher.group(2).length() + 1,
                    matcher.group(3).length(), matcher.group(4)));
        }
        return new Compilation(exit == 0, errors, log);
    }
}
