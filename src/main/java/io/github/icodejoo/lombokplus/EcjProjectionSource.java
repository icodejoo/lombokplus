package io.github.icodejoo.lombokplus;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.eclipse.EclipseAST;
import lombok.eclipse.EclipseNode;
import lombok.patcher.Symbols;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ast.ASTNode;
import org.eclipse.jdt.internal.compiler.ast.AbstractVariableDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.ImportReference;
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference;
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeReference;
import org.eclipse.jdt.internal.compiler.ast.Wildcard;
import org.eclipse.jdt.internal.compiler.batch.CompilationUnit;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.parser.Parser;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.eclipse.jdt.internal.compiler.problem.ProblemReporter;

import static io.github.icodejoo.lombokplus.Projection.*;
import static lombok.eclipse.handlers.EclipseHandlerUtil.copyType;
import static lombok.eclipse.handlers.EclipseHandlerUtil.isGenerated;
import static lombok.eclipse.handlers.EclipseHandlerUtil.setGeneratedBy;

/** 在普通绑定阶段之前，读取来源类型的源码字段并在其导入上下文中限定类型名。 */
final class EcjProjectionSource {
    /** 批处理使用分离源码目录时可追加的根，分隔符和 Java 类路径一致。 */
    private static final String ROOT_PROPERTY = "lombokplus.sourceRoots";
    /** 避免辅助解析重入 Lombok 变换的 patcher 标记。 */
    private static final String DISABLE_LOMBOK = "lombok.disable";
    /** 源码文件扩展名。 */
    static final String JAVA_EXTENSION = ".java";
    /** Java 隐式导入的包。 */
    private static final String JAVA_LANG = "java.lang";
    /** 包成员分隔符。 */
    private static final char DOT = '.';

    /** 来源类型的全名。 */
    private final String qualifiedName;
    /** 来源文件的编译单元。 */
    private final CompilationUnitDeclaration unit;
    /** 来源类型的声明。 */
    private final TypeDeclaration type;
    /** 查找同包类型时使用的源码根。 */
    private final Set<Path> roots;

    /** 保留 jdtls 的活跃编译单元，通过 Java 模型查找其可见二进制依赖。 */
    private final ICompilationUnit binaryContext;

    /** 二进制签名转换出的类型名已经带限定。 */
    private final boolean binary;

    /** 记录来源声明和限定类型名所需的上下文。 */
    private EcjProjectionSource(String qualifiedName, CompilationUnitDeclaration unit, TypeDeclaration type,
                                Set<Path> roots, ICompilationUnit binaryContext, boolean binary) {
        this.qualifiedName = qualifiedName;
        this.unit = unit;
        this.type = type;
        this.roots = roots;
        this.binaryContext = binaryContext;
        this.binary = binary;
    }

    /** 以当前 handler 的活跃编译单元和源码根建立查找上下文。 */
    static EcjProjectionSource current(EclipseNode targetNode) {
        var unit = (CompilationUnitDeclaration) targetNode.top().get();
        var declaration = (TypeDeclaration) targetNode.get();
        String name = new String(declaration.name);
        for (EclipseNode parent = targetNode.up(); parent != null; parent = parent.up()) {
            if (parent.get() instanceof TypeDeclaration owner) name = inPackage(new String(owner.name), name);
        }
        return new EcjProjectionSource(inPackage(packageName(unit), name), unit, declaration, sourceRoots(targetNode, unit),
                unit.compilationResult.compilationUnit, false);
    }

    /** 从声明所在的源码上下文查找下一层，跨文件时继续使用同一组源码根。 */
    EcjProjectionSource read(TypeReference literal) throws IOException {
        if (literal.dimensions() != 0 || literal.isBaseTypeReference()) {
            throw new IllegalArgumentException(Projection.SOURCE_REQUIRED);
        }
        char[][] tokens = literal.getTypeName();
        String name = join(tokens);
        String imported = explicitImport(unit, new String(tokens[0]));
        for (String owner = qualifiedName; !owner.equals(packageName(unit)) && !owner.isEmpty();) {
            String nested = inPackage(owner, name);
            var declaration = findType(unit, nested);
            if (declaration != null) return new EcjProjectionSource(nested, unit, declaration, roots, binaryContext, false);
            int last = owner.lastIndexOf(DOT);
            owner = last < 0 ? "" : owner.substring(0, last);
        }
        if (imported != null) {
            return requireSource(imported + joinTail(tokens));
        }

        EcjProjectionSource local = locate(inPackage(packageName(unit), name));
        if (local != null) return local;
        if (tokens.length > 1) {
            EcjProjectionSource qualified = locate(name);
            if (qualified != null) return qualified;
        }
        EcjProjectionSource found = null;
        if (unit.imports != null) {
            for (ImportReference entry : unit.imports) {
                if ((entry.bits & ASTNode.OnDemand) == 0 || entry.isStatic()) continue;
                EcjProjectionSource candidate = locate(inPackage(join(entry.tokens), name));
                if (candidate == null) continue;
                if (found != null) throw new IllegalArgumentException(Projection.SOURCE_REQUIRED);
                found = candidate;
            }
        }
        if (found != null || roots.isEmpty()) return found;
        // Lombok 在 diet parse 返回时运行，这时没有 LookupEnvironment 已绑定字段可供读取。
        throw new IllegalArgumentException(ECJ_SOURCE_REQUIRED);
    }

    /** 查找显式导入的类型，真实工程中缺失时上报来源错误。 */
    private EcjProjectionSource requireSource(String name) throws IOException {
        EcjProjectionSource source = locate(name);
        if (source != null || roots.isEmpty()) return source;
        throw new IllegalArgumentException(ECJ_SOURCE_REQUIRED);
    }

    /** 依次查找活跃编译单元、保存的源码和可见 class 文件。 */
    private EcjProjectionSource locate(String name) throws IOException {
        TypeDeclaration local = findType(unit, name);
        if (local != null) return new EcjProjectionSource(name, unit, local, roots, binaryContext, false);
        for (String candidate = name; !candidate.isEmpty();) {
            Path path = findSource(candidate, roots);
            if (path != null) {
                var source = parse(path);
                TypeDeclaration declaration = findType(source, name);
                if (declaration != null) return new EcjProjectionSource(name, source, declaration, roots, binaryContext, false);
            }
            int last = candidate.lastIndexOf(DOT);
            if (last < 0) break;
            candidate = candidate.substring(0, last);
        }
        var binary = EcjBinaryProjection.read(name, binaryContext);
        if (binary == null) return null;
        TypeDeclaration declaration = findType(binary, name);
        return declaration == null ? null : new EcjProjectionSource(name, binary, declaration, roots, binaryContext, true);
    }

    /** 按源码或二进制声明顺序提供实例字段和 record 组件。 */
    Map<String, AbstractVariableDeclaration> fields() {
        var result = new LinkedHashMap<String, AbstractVariableDeclaration>();
        for (var field : type.protoFieldDeclarations()) {
            if ((field.getKind() == AbstractVariableDeclaration.FIELD
                    || field.getKind() == AbstractVariableDeclaration.RECORD_COMPONENT)
                    && (field.modifiers & ClassFileConstants.AccStatic) == 0 && !isGenerated(field)) {
                result.put(new String(field.name), field);
            }
        }
        return result;
    }

    /** 提供辅助编译单元里的真实类型声明。 */
    TypeDeclaration declaration() {
        return type;
    }

    /** 在辅助编译单元中复用 Lombok 的注解名和作用域解析。 */
    EclipseNode declarationNode() {
        return new EclipseAST(unit).get(type);
    }

    /** 返回错误消息使用的来源全名。 */
    String qualifiedName() {
        return qualifiedName;
    }

    /** 判断来源是否用组件访问器。 */
    boolean isRecord() {
        return type.isRecord();
    }

    /** 为工厂创建已限定的来源类型引用。 */
    TypeReference typeReference(ASTNode source) {
        char[][] tokens = CharOperation.splitOn(DOT, qualifiedName.toCharArray());
        long position = EclipseProjection.position(source);
        if (tokens.length == 1) return new SingleTypeReference(tokens[0], position);
        long[] positions = new long[tokens.length];
        Arrays.fill(positions, position);
        return new QualifiedTypeReference(tokens, positions);
    }

    /** 在来源文件的上下文中限定类型引用，并复制数组、泛型参数及通配符上界或下界。 */
    TypeReference qualify(TypeReference reference, ASTNode position) {
        if (reference.isBaseTypeReference()) {
            TypeReference base = copyType(reference, position);
            base.annotations = null;
            base.setAnnotationsOnDimensions(null);
            base.bits &= ~ASTNode.HasTypeAnnotations;
            return base;
        }
        if (reference instanceof Wildcard wildcard) {
            var result = new Wildcard(wildcard.kind);
            if (wildcard.bound != null) result.bound = qualify(wildcard.bound, position);
            result.sourceStart = position.sourceStart;
            result.sourceEnd = position.sourceEnd;
            return setGeneratedBy(result, position);
        }

        char[][] original = reference.getTypeName();
        char[][] tokens = qualifyName(original);
        long[] positions = new long[tokens.length];
        Arrays.fill(positions, EclipseProjection.position(position));
        int dimensions = reference.dimensions();
        TypeReference[][] arguments = reference.getTypeArguments();
        if (arguments != null) {
            var qualifiedArguments = new TypeReference[tokens.length][];
            int shift = tokens.length - original.length;
            for (int index = 0; index < arguments.length; index++) {
                var part = arguments[index];
                if (part == null) continue;
                qualifiedArguments[index + shift] = Arrays.stream(part)
                        .map(argument -> qualify(argument, position)).toArray(TypeReference[]::new);
            }
            return setGeneratedBy(new ParameterizedQualifiedTypeReference(tokens, qualifiedArguments, dimensions,
                    positions), position);
        }
        TypeReference result = dimensions == 0 ? new QualifiedTypeReference(tokens, positions)
                : new ArrayQualifiedTypeReference(tokens, dimensions, positions);
        return setGeneratedBy(result, position);
    }

    /** 从显式导入、来源类型、同包源码和 java.lang 中还原类型全名。 */
    private char[][] qualifyName(char[][] tokens) {
        String first = new String(tokens[0]);
        if (type.typeParameters != null && Arrays.stream(type.typeParameters)
                .anyMatch(parameter -> CharOperation.equals(parameter.name, tokens[0]))) {
            throw new IllegalArgumentException(Projection.TYPE_VARIABLE);
        }
        if (binary) return tokens;
        String prefix = explicitImport(unit, first);
        String samePackage = inPackage(packageName(unit), first);
        if (type.memberTypes != null && Arrays.stream(type.memberTypes)
                .anyMatch(member -> CharOperation.equals(member.name, tokens[0]))) {
            prefix = inPackage(qualifiedName, first);
        } else if (prefix == null && (findType(unit, samePackage) != null || findSource(samePackage, roots) != null)) {
            prefix = samePackage;
        } else if (prefix == null && tokens.length > 1 && Character.isLowerCase(first.charAt(0))) {
            // 以小写段开头的多段名称是已限定类型。
            return tokens;
        } else if (prefix == null) {
            prefix = onDemandType(first);
        }
        if (prefix == null) {
            throw new IllegalArgumentException("无法解析来源字段类型「" + join(tokens) + "」，请使用全名或显式导入");
        }
        return CharOperation.splitOn(DOT, (prefix + joinTail(tokens)).toCharArray());
    }

    /** 类型绑定前单独做 diet parse，同批来源可能没有绑定，等到 post-diet 又会错过目标组件绑定。 */
    private static CompilationUnitDeclaration parse(Path path) throws IOException {
        return parse(path.toString(), Files.readString(path, StandardCharsets.UTF_8).toCharArray());
    }

    /** 使用同一组源码级别选项解析磁盘源码和二进制字段 AST。 */
    static CompilationUnitDeclaration parse(String filename, char[] contents) {
        var input = new CompilationUnit(contents, filename, StandardCharsets.UTF_8.name());
        var options = new CompilerOptions(Map.of(
                CompilerOptions.OPTION_Source, CompilerOptions.VERSION_25,
                CompilerOptions.OPTION_Compliance, CompilerOptions.VERSION_25,
                CompilerOptions.OPTION_TargetPlatform, CompilerOptions.VERSION_25));
        var parser = new Parser(new ProblemReporter(DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                options, new DefaultProblemFactory(Locale.ROOT)), false);
        Symbols.push(DISABLE_LOMBOK);
        try {
            return parser.dietParse(input, new CompilationResult(input, 0, 1, options.maxProblemsPerUnit));
        } finally {
            Symbols.pop();
        }
    }

    /** 先定位目标文件的源码根，再追加批处理显式指定的根。 */
    private static Set<Path> sourceRoots(EclipseNode targetNode, CompilationUnitDeclaration target) {
        var roots = new LinkedHashSet<Path>();
        var location = targetNode.getAst().getAbsoluteFileLocation();
        Path inferred = location != null && "file".equalsIgnoreCase(location.getScheme())
                ? sourceRoot(Path.of(location), target.currentPackage) : null;
        if (inferred == null && target.getFileName() != null) {
            try {
                inferred = sourceRoot(Path.of(new String(target.getFileName())), target.currentPackage);
            } catch (InvalidPathException ignored) {
                // 虚拟文件名可能无法表示为本机路径。
            }
        }
        if (inferred != null) roots.add(inferred);
        String additional = System.getProperty(ROOT_PROPERTY, "");
        for (String root : additional.split(Pattern.quote(File.pathSeparator))) {
            if (!root.isBlank()) roots.add(Path.of(root));
        }
        return roots;
    }

    /** 只有现有目录的结尾与包的各段匹配时，才推断它的源码根。 */
    private static Path sourceRoot(Path file, ImportReference pkg) {
        Path directory = file.toAbsolutePath().normalize().getParent();
        if (directory == null || !Files.isDirectory(directory)) return null;
        if (pkg != null) {
            for (int index = pkg.tokens.length - 1; index >= 0; index--) {
                if (directory.getFileName() == null
                        || !directory.getFileName().toString().equals(new String(pkg.tokens[index]))) return null;
                directory = directory.getParent();
            }
        }
        return directory;
    }

    /** 在提供的源码根中定位包路径和文件名。 */
    private static Path findSource(String name, Set<Path> roots) {
        String relative = name.replace(DOT, File.separatorChar) + JAVA_EXTENSION;
        for (Path root : roots) {
            Path candidate = root.resolve(relative);
            if (Files.isRegularFile(candidate)) return candidate;
        }
        return null;
    }

    /** 在编译单元中按全名查找顶层或成员类型。 */
    private static TypeDeclaration findType(CompilationUnitDeclaration unit, String name) {
        return findType(unit.types, packageName(unit), name);
    }

    /** 仅沿匹配前缀的类型继续查找成员类型。 */
    private static TypeDeclaration findType(TypeDeclaration[] types, String owner, String name) {
        if (types == null) return null;
        for (TypeDeclaration type : types) {
            String qualified = inPackage(owner, new String(type.name));
            if (name.equals(qualified)) return type;
            if (name.startsWith(qualified + DOT)) return findType(type.memberTypes, qualified, name);
        }
        return null;
    }

    /** 返回文件中的非静态显式导入。 */
    private static String explicitImport(CompilationUnitDeclaration unit, String name) {
        if (unit.imports == null) return null;
        for (ImportReference entry : unit.imports) {
            if ((entry.bits & ASTNode.OnDemand) == 0 && !entry.isStatic()
                    && name.equals(new String(entry.getSimpleName()))) return join(entry.tokens);
        }
        return null;
    }

    /** 搜索隐式导入、平台模块和已知源码目录中的按需导入。 */
    private String onDemandType(String name) {
        var candidates = new LinkedHashSet<String>();
        String implicit = inPackage(JAVA_LANG, name);
        if (isPlatformType(implicit)) candidates.add(implicit);
        if (unit.imports != null) {
            for (ImportReference entry : unit.imports) {
                if ((entry.bits & ASTNode.OnDemand) == 0 || entry.isStatic()) continue;
                String candidate = inPackage(join(entry.tokens), name);
                if (findSource(candidate, roots) != null || isPlatformType(candidate)) candidates.add(candidate);
            }
        }
        return candidates.size() == 1 ? candidates.iterator().next() : null;
    }

    /** 确认平台类型存在，且不执行类的初始化。 */
    private static boolean isPlatformType(String qualified) {
        try {
            Class.forName(qualified, false, ClassLoader.getPlatformClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** 读取单元的包名。 */
    private static String packageName(CompilationUnitDeclaration unit) {
        return unit.currentPackage == null ? "" : join(unit.currentPackage.tokens);
    }

    /** 将类型名放到指定包中。 */
    private static String inPackage(String pkg, String name) {
        return pkg.isEmpty() ? name : pkg + DOT + name;
    }

    /** 取得限定类型名的最后一段。 */
    static String simpleName(String name) {
        return name.substring(name.lastIndexOf(DOT) + 1);
    }

    /** 拼接 ECJ 的名称分段。 */
    private static String join(char[][] name) {
        return new String(CharOperation.concatWith(name, DOT));
    }

    /** 拼接已限定首段之后的成员类型。 */
    private static String joinTail(char[][] name) {
        return name.length == 1 ? "" : DOT + join(Arrays.copyOfRange(name, 1, name.length));
    }
}
