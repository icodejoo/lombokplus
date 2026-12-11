package io.github.icodejoo.lombokplus;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.impl.compiled.ClsClassImpl;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.LightProjectDescriptor;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import com.intellij.util.PathUtil;
import java.lang.ref.Reference;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.jetbrains.annotations.NotNull;

/** 用 IDEA 的 Java 高亮和解析引擎验证生成成员可用且签名正确。 */
public final class ProjectionHighlightingTest extends LightJavaCodeInsightFixtureTestCase {
    /** 许多夹具共用的投影类型名。 */
    private static final String USER_VO = "UserVO";
    /** 用于方法查找和参数顺序检查的标识符。 */
    private static final String ID = "id";
    /** 普通类中 id 字段的生成访问器名称。 */
    private static final String GET_ID = "getId";
    /** 用于测试类型和缓存变更的 long 类型文本。 */
    private static final String LONG = "long";
    /** 只装入编译后来源类的测试库名称。 */
    private static final String BINARY_LIBRARY = "projection-source";
    /** 直接用字符串配置高亮的测试文件名。 */
    private static final String USE_FILE = "Use.java";

    /** 测试夹具直接复用源码注解，无需把编译器扩展放入测试工程。 */
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        myFixture.copyDirectoryToProject("annotations", "");
    }

    /** 为测试工程启用含 record 的 Java 语言级别。 */
    @Override
    protected @NotNull LightProjectDescriptor getProjectDescriptor() {
        return JAVA_21;
    }

    /** 指定真实注解源文件所在的夹具目录。 */
    @Override
    protected String getTestDataPath() {
        return "src/test/resources";
    }

    /** 投影 record 的访问器、工厂和构造器可用，同样的无注解调用仍应标红。 */
    public void testPickRecordAndUnannotatedControl() {
        highlight("""
                import io.github.icodejoo.lombokplus.Pick;

                record User(long id, String username) {}
                @Pick(from = User.class, fields = {"id", "username"}) record UserVO() {}
                record Plain() {}
                class Use {
                    long selected(User user) { return UserVO.from(user).id(); }
                    UserVO construct() { return new UserVO(1L, "a"); }
                    void control(Plain plain, User user) {
                        Plain.<error>from</error>(user);
                        plain.<error>id</error>();
                        new Plain<error descr="Expected no arguments but found 2">(1L, "a")</error>;
                    }
                }
                """);
        var id = localClass(USER_VO).findMethodsByName(ID, false);
        assertSize(1, id);
        assertInstanceOf(id[0], SyntheticElement.class);
        assertInstanceOf(id[0].getNavigationElement(), PsiAnnotation.class);
        assertEquals(LONG, id[0].getReturnType().getCanonicalText());
    }

    /** 别名两侧可留空白，无效别名不会阻止同一清单中其余成员生成。 */
    public void testPickAliasesAndMalformedEntries() {
        highlight("""
                import io.github.icodejoo.lombokplus.Pick;

                record User(long id, String username, int count) {}
                @Pick(from = User.class, fields = {" id : userId ", "username", "count:x:y", "count:class"})
                record UserVO() {}
                class Use {
                    long accessor(UserVO vo) { return vo.userId(); }
                    String name(UserVO vo) { return vo.username(); }
                    void absent(UserVO vo) {
                        vo.<error>id</error>();
                        vo.<error>count</error>();
                    }
                }
                """);
    }

    /** Omit 先排除再重命名，剩余字段以来源声明顺序进入构造器。 */
    public void testOmitKeepsDeclarationOrderAndAppliesAliases() {
        highlight("""
                import io.github.icodejoo.lombokplus.Omit;

                record User(long id, String username, int password) {}
                @Omit(from = User.class, fields = "password", alias = {"id:userId", "password:secret"})
                record UserVO() {}
                class Use {
                    long accessor(User user) { return UserVO.from(user).userId(); }
                    UserVO construct() { return new UserVO(1L, "a"); }
                    void excluded(UserVO vo) {
                        vo.<error>id</error>();
                        vo.<error>password</error>();
                        vo.<error>secret</error>();
                    }
                }
                """);
    }

    /** 每条重复注解提供一个来源参数，调换顺序或少传参数都会标红。 */
    public void testRepeatedPickMaintainsSourceParameterOrder() {
        myFixture.configureByText(USE_FILE, """
                import io.github.icodejoo.lombokplus.Pick;

                record Order(int number) {}
                record User(String username) {}
                @Pick(from = Order.class, fields = "number")
                @Pick(from = User.class, fields = "username")
                record OrderVO() {}
                class Use {
                    String valid(Order order, User user) { return OrderVO.from(order, user).username(); }
                    OrderVO construct() { return new OrderVO(7, "a"); }
                    void invalid(Order order, User user) {
                        OrderVO.from<error descr="Expected 2 arguments but found 1">(order)</error>;
                        OrderVO.from<error descr="'from(Order, User)' in 'OrderVO' cannot be applied to '(User, Order)'">(user, order)</error>;
                    }
                }
                """);
        // IDEA 的重复注解检查需要声明的 AST。配置使用方后加载，并像高亮夹具一样保留强引用。
        var annotationTrees = new ArrayList<ASTNode>();
        for (String file : List.of("Pick.java", "Picks.java")) {
            var declaration = myFixture.findFileInTempDir("io/github/icodejoo/lombokplus/" + file);
            annotationTrees.add(getPsiManager().findFile(declaration).getNode());
        }
        myFixture.checkHighlighting();
        Reference.reachabilityFence(annotationTrees);
    }

    /** 空 Pick 不参与生成，其他注解的访问器、构造器和工厂仍能解析。 */
    public void testEmptyPickDoesNotSuppressOtherProjections() {
        myFixture.configureByText(USE_FILE, """
                import io.github.icodejoo.lombokplus.Pick;

                record User(long id) {}
                record Empty(int ignored) {}
                @Pick(from = User.class, fields = "id")
                @Pick(from = Empty.class, fields = {}) record UserVO() {}
                @Pick(from = Empty.class, fields = {}) record InvalidVO() {}
                """);
        var target = localClass(USER_VO);
        var accessors = target.findMethodsByName(ID, false);
        assertSize(1, accessors);
        assertEquals(LONG, accessors[0].getReturnType().getCanonicalText());
        var factories = target.findMethodsByName(Projection.FROM, false);
        assertSize(1, factories);
        assertSize(1, factories[0].getParameterList().getParameters());
        assertTrue(Arrays.stream(target.getConstructors()).anyMatch(constructor ->
                constructor.getParameterList().getParametersCount() == 1));
        assertEmpty(localClass("InvalidVO").findMethodsByName(Projection.FROM, false));
    }

    /** record 构造器先取投影字段，工厂先取来源，两者最后都取额外组件。 */
    public void testRecordExtrasFollowProjectedFields() {
        highlight("""
                import io.github.icodejoo.lombokplus.Pick;

                record User(long id, String username) {}
                @Pick(from = User.class, fields = {"username", "id"}) record UserVO(Integer sex) {}
                class Use {
                    Integer valid(User user) { return UserVO.from(user, 1).sex(); }
                    UserVO construct() { return new UserVO("a", 1L, 1); }
                    void missingExtra(User user) { UserVO.from<error descr="Expected 2 arguments but found 1">(user)</error>; }
                }
                """);
        var projected = Arrays.stream(localClass(USER_VO).getConstructors())
                .filter(constructor -> constructor.getParameterList().getParametersCount() == 3).findFirst().orElseThrow();
        assertTrue(projected.hasModifierProperty(PsiModifier.PUBLIC));
        assertEquals(List.of("username", ID, "sex"),
                Arrays.stream(projected.getParameterList().getParameters()).map(parameter -> parameter.getName()).toList());
    }

    /** record 的规范构造器保留可变参数，静态工厂和组件访问器使用数组类型。 */
    public void testRecordVarargsExtraKeepsConstructorVarargs() {
        highlight("""
                record User(long id) {}
                @io.github.icodejoo.lombokplus.Pick(from = User.class, fields = "id")
                record UserVO(String... tags) {}
                class Use {
                    UserVO construct() { return new UserVO(1L, "a", "b"); }
                    UserVO noTags() { return new UserVO(1L); }
                    String[] factory(User user) { return UserVO.from(user, new String[]{"a"}).tags(); }
                }
                """);
        var target = localClass(USER_VO);
        var constructor = Arrays.stream(target.getConstructors())
                .filter(candidate -> candidate.getParameterList().getParametersCount() == 2).findFirst().orElseThrow();
        assertTrue(constructor.isVarArgs());
        var factories = target.findMethodsByName(Projection.FROM, false);
        assertSize(1, factories);
        assertFalse(factories[0].isVarArgs());
        assertInstanceOf(factories[0].getParameterList().getParameters()[1].getType(), PsiArrayType.class);
    }

    /** 上游在另一个文件且后添加时，下游仍能读取别名和手写组件。 */
    public void testChainedProjectionAcrossFilesInReverseOrder() {
        var downstream = myFixture.addFileToProject("views/FinalVO.java", """
                package views;
                import io.github.icodejoo.lombokplus.Pick;
                @Pick(from = BaseVO.class, fields = {"userId:uid", "sex"}) public record FinalVO() {}
                class Use {
                    long id(BaseVO base) { return FinalVO.from(base).uid(); }
                    Integer sex() { return new FinalVO(1L, 1).sex(); }
                    void invalid(FinalVO vo) { vo.<error>userId</error>(); }
                }
                """).getVirtualFile();
        myFixture.addFileToProject("views/BaseVO.java", """
                package views;
                import io.github.icodejoo.lombokplus.*;
                @Picks(@Pick(from = User.class, fields = "id:userId")) public record BaseVO(Integer sex) {}
                """);
        myFixture.addFileToProject("views/User.java", "package views; public record User(long id) {}");
        myFixture.configureFromExistingVirtualFile(downstream);
        myFixture.checkHighlighting();
    }

    /** class 的字段是私有 final，getter 保留基本类型、数组和嵌套泛型。 */
    public void testClassProjectionWithInstanceFieldsAndExactTypes() {
        highlight("""
                import io.github.icodejoo.lombokplus.Omit;
                import java.util.List;

                class User {
                    static int ignored;
                    List<String[]> names;
                    boolean active;
                    boolean isAdmin;
                    Boolean verified;
                }
                @Omit(from = User.class, fields = {}) class UserVO {
                    List<String[]> internal() { return names; }
                }
                class Use {
                    List<String[]> valid(User user) { return UserVO.from(user).getNames(); }
                    UserVO construct() { return new UserVO(List.of(), true, false, null); }
                    boolean active(UserVO vo) { return vo.isActive() && vo.isAdmin() && vo.getVerified(); }
                    void invalid(UserVO vo) { vo.<error>getIgnored</error>(); }
                }
                """);
        var field = localClass(USER_VO).findFieldByName("names", false);
        assertNotNull(field);
        assertInstanceOf(field, SyntheticElement.class);
        assertInstanceOf(field.getNavigationElement(), PsiAnnotation.class);
        assertTrue(field.hasModifierProperty(PsiModifier.PRIVATE));
        assertTrue(field.hasModifierProperty(PsiModifier.FINAL));
        assertEquals("java.util.List<java.lang.String[]>", field.getType().getCanonicalText());
    }

    /** 普通类通过 Omit 引用库中的编译类，应用别名并排除指定字段与静态字段。 */
    public void testClassOmitAliasFromBinaryLibrary() throws Exception {
        String className = BinarySource.class.getName();
        String classEntry = className.replace('.', '/') + ".class";
        var libraryJar = FileUtil.createTempFile(BINARY_LIBRARY, ".jar", true);
        try (var bytes = BinarySource.class.getResourceAsStream("/" + classEntry);
             var jar = new JarOutputStream(Files.newOutputStream(libraryJar.toPath()))) {
            assertNotNull(bytes);
            jar.putNextEntry(new JarEntry(classEntry));
            bytes.transferTo(jar);
            jar.closeEntry();
        }
        var module = myFixture.getModule();
        PsiTestUtil.addLibrary(getTestRootDisposable(), module, BINARY_LIBRARY, libraryJar.getParent(), libraryJar.getName());
        var source = JavaPsiFacade.getInstance(getProject()).findClass(className, module.getModuleWithLibrariesScope());
        assertInstanceOf(source, ClsClassImpl.class);
        highlight("""
                import io.github.icodejoo.lombokplus.BinarySource;
                import io.github.icodejoo.lombokplus.Omit;

                @Omit(from = BinarySource.class, fields = "secret", alias = "id:userId") class UserVO {}
                class Use {
                    long accessor(BinarySource source) { return UserVO.from(source).getUserId(); }
                    UserVO construct() { return new UserVO(1L); }
                    void excluded(UserVO vo) {
                        vo.<error>getId</error>();
                        vo.<error>getSecret</error>();
                        vo.<error>getIgnored</error>();
                    }
                }
                """);
    }

    /** 索引期间不返回合成成员，恢复智能模式后同一目标仍可增广。 */
    public void testDumbModeSkipsAugmentationUntilIndexesReturn() {
        myFixture.configureByText(USE_FILE, """
                import io.github.icodejoo.lombokplus.Pick;

                record User(long id) {}
                @Pick(from = User.class, fields = "id") class UserVO {}
                """);
        var project = getProject();
        var target = localClass(USER_VO);
        var provider = new ProjectionAugmentProvider();
        assertSize(1, provider.getAugments(target, PsiMethod.class, GET_ID));
        DumbModeTestUtils.runInDumbModeSynchronously(project, () -> {
            assertTrue(DumbService.isDumb(project));
            assertEmpty(provider.getAugments(target, PsiMethod.class, GET_ID));
            assertEmpty(provider.getAugments(target, PsiField.class, ID));
        });
        assertFalse(DumbService.isDumb(project));
        assertSize(1, provider.getAugments(target, PsiField.class, ID));
        assertSize(1, provider.getAugments(target, PsiMethod.class, GET_ID));
    }

    /** 两种容器展开后与直接注解合并，保持容器及子注解的书写顺序。 */
    public void testPickAndOmitContainersAndNestedTarget() {
        highlight("""
                import io.github.icodejoo.lombokplus.*;

                class Use {
                    record A(int a, int skip) {}
                    record B(long b) {}
                    record C(String c, int skip) {}
                    record D(boolean d, int skip) {}
                    @Picks({@Pick(from = A.class, fields = "a"), @Pick(from = B.class, fields = "b")})
                    @Omits({@Omit(from = C.class, fields = "skip"), @Omit(from = D.class, fields = "skip", alias = "d:active")})
                    record VO() {}
                    boolean selected(A a, B b, C c, D d) { return VO.from(a, b, c, d).active(); }
                    VO construct() { return new VO(1, 2L, "c", true); }
                }
                """);
    }

    /** 投影环只让生成成员缺失，不抛异常，并且不影响同文件中的正常投影。 */
    public void testCycleDoesNotAugmentEitherType() {
        highlight("""
                import io.github.icodejoo.lombokplus.Pick;

                @Pick(from = B.class, fields = "id") record A(long id) {}
                @Pick(from = A.class, fields = "id") record B() {}
                record Source(long id) {}
                @Pick(from = Source.class, fields = "id") record Independent() {}
                class Use {
                    void cycle(A a, B b) {
                        A.<error>from</error>(b, 1L);
                        B.<error>from</error>(a);
                        b.<error>id</error>();
                    }
                    long valid(Source source) { return Independent.from(source).id(); }
                }
                """);
        assertEmpty(localClass("A").findMethodsByName(Projection.FROM, false));
        assertEmpty(localClass("B").findMethodsByName(Projection.FROM, false));
    }

    /**
     * IDE 容错用例，检查手写成员与同签名的生成成员不会重复。
     * 编译器会对手写构造器和 {@code from} 报错，这种写法只用于验证编辑器去重。
     */
    public void testHandwrittenMembersAreNotDuplicated() {
        highlight("""
                import io.github.icodejoo.lombokplus.Pick;

                record Source(long id) {}
                @Pick(from = Source.class, fields = "id") class UserVO {
                    private final long id;
                    UserVO(long id) { this.id = id; }
                    public long getId() { return id; }
                    public static UserVO from(Source source) { return new UserVO(source.id()); }
                }
                class Use {
                    long valid(Source source) { return UserVO.from(source).getId(); }
                }
                """);
        var target = localClass(USER_VO);
        assertSize(1, target.getFields());
        assertSize(1, target.findMethodsByName(GET_ID, false));
        assertSize(1, target.getConstructors());
        assertSize(1, target.findMethodsByName(Projection.FROM, false));
    }

    /** 测试工程只额外加入真正的 Lombok 注解库，验证两个插件的 getter 同时可解析。 */
    public void testCoexistsWithBundledLombokData() {
        Module module = myFixture.getModule();
        var lombokJar = new java.io.File(PathUtil.getJarPathForClass(lombok.Data.class));
        PsiTestUtil.addLibrary(getTestRootDisposable(), module, "lombok", lombokJar.getParent(), lombokJar.getName());
        highlight("""
                import io.github.icodejoo.lombokplus.Pick;
                import lombok.Data;

                record Source(long id) {}
                @Data @Pick(from = Source.class, fields = "id") class UserVO {
                    private String nickname;
                }
                class Use {
                    long projection(Source source) { return UserVO.from(source).getId(); }
                    String lombok(UserVO vo) { return vo.getNickname(); }
                    UserVO construct() { return new UserVO(1L); }
                }
                """);
        assertSize(1, localClass(USER_VO).findMethodsByName(GET_ID, false));
    }

    /** 泛型来源可选独立于类型变量的字段，含未绑定变量的字段交给编译器报告。 */
    public void testGenericSourceAndGenericRecordFactory() {
        highlight("""
                import io.github.icodejoo.lombokplus.Pick;
                import java.util.List;

                record Source<T>(long id, List<T[]> unknown) {}
                @Pick(from = Source.class, fields = "id") record UserVO<N extends Number>(N extra) {}
                @Pick(from = Source.class, fields = "unknown") record Unsupported() {}
                class Use {
                    UserVO<Integer> valid(Source<String> source) { return UserVO.from(source, 1); }
                    void invalid(Source<String> source) { Unsupported.<error>from</error>(source); }
                }
                """);
    }

    /** Omit 含未绑定类型时整条跳过，前面的 Pick 仍提供完整投影。 */
    public void testOmitWithUnboundTypeDoesNotLeavePartialProjection() {
        highlight("""
                import io.github.icodejoo.lombokplus.Omit;
                import io.github.icodejoo.lombokplus.Pick;

                record User(long id) {}
                record Source<T>(long other, T unknown) {}
                @Pick(from = User.class, fields = "id")
                @Omit(from = Source.class, fields = {}) record UserVO() {}
                class Use {
                    long valid(User source) { return UserVO.from(source).id(); }
                    void invalid(UserVO vo) { vo.<error>other</error>(); }
                }
                """);
    }

    /** 修改上游源码后，下游的缓存失效并重新读到新的字段类型。 */
    public void testSourceEditInvalidatesCachedMembers() {
        VirtualFile source = myFixture.addFileToProject("views/Source.java", "package views; public record Source(int id) {}")
                .getVirtualFile();
        highlight("""
                import io.github.icodejoo.lombokplus.Pick;
                import views.Source;
                @Pick(from = Source.class, fields = "id") record UserVO() {}
                class Use { int value(Source source) { return UserVO.from(source).id(); } }
                """);
        var target = localClass(USER_VO);
        assertEquals("int", target.findMethodsByName(ID, false)[0].getReturnType().getCanonicalText());
        var documents = PsiDocumentManager.getInstance(getProject());
        var document = documents.getDocument(getPsiManager().findFile(source));
        assertNotNull(document);
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("package views; public record Source(long id) {}"));
        documents.commitAllDocuments();
        assertEquals(LONG, target.findMethodsByName(ID, false)[0].getReturnType().getCanonicalText());
    }

    /** 其他包的同名注解不会触发字段或工厂生成。 */
    public void testUnrelatedPickAnnotationDoesNotAugment() {
        highlight("""
                @interface Pick { Class<?> from(); String[] fields(); }
                record Source(long id) {}
                @Pick(from = Source.class, fields = "id") record UserVO() {}
                class Use { void invalid(Source source) { UserVO.<error>from</error>(source); } }
                """);
    }

    /** 用错误标记校验完整的 Java 高亮结果。 */
    private void highlight(String code) {
        myFixture.configureByText(USE_FILE, code);
        myFixture.checkHighlighting();
    }

    /** 取当前测试文件中的顶层类型，供签名和导航断言使用。 */
    private PsiClass localClass(String name) {
        return Arrays.stream(((PsiJavaFile) myFixture.getFile()).getClasses())
                .filter(candidate -> name.equals(candidate.getName())).findFirst().orElseThrow();
    }
}
