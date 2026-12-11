package io.github.icodejoo.lombokplus;

import com.intellij.openapi.progress.ProgressManager;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiAnnotationMemberValue;
import com.intellij.psi.PsiArrayInitializerMemberValue;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassObjectAccessExpression;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiEllipsisType;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.impl.source.PsiExtensibleClass;
import com.intellij.psi.util.JavaPsiRecordUtil;
import com.intellij.psi.util.PsiTypesUtil;
import com.intellij.psi.util.PsiUtil;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

import static io.github.icodejoo.lombokplus.Projection.ALIAS;
import static io.github.icodejoo.lombokplus.Projection.ALIAS_SEPARATOR;
import static io.github.icodejoo.lombokplus.Projection.FIELDS;
import static io.github.icodejoo.lombokplus.Projection.FROM;
import static io.github.icodejoo.lombokplus.Projection.VALUE;

/** 从 Java 声明读取投影，留在 PSI 类型层，不查询其他插件补出的成员。 */
final class ProjectionModel {
    /** 注解按全限定名识别，插件不需要装载这些注解的 Java 类。 */
    private static final String ANNOTATION_PACKAGE = "io.github.icodejoo.lombokplus.";

    /** 标记投影的选择方式及是否需要展开容器。 */
    private enum Kind {
        /** 按清单保留字段。 */
        PICK,
        /** 按清单排除字段。 */
        OMIT,
        /** 保留注解的数组容器。 */
        PICKS,
        /** 排除注解的数组容器。 */
        OMITS
    }

    /** 一条已展开的声明及其选择方式。 */
    private record Request(PsiAnnotation annotation, PsiAnnotation navigation, Kind kind) {}

    /** 用于签名的名称和原始 PSI 类型。 */
    record Parameter(String name, PsiType type) {}

    /** 一个生成字段及其导航目标。 */
    record Field(Parameter parameter, PsiAnnotation annotation) {}

    /** 工厂参数所用的来源类型及其导航目标。 */
    record Source(PsiClassType type, PsiAnnotation annotation) {}

    /** 以来源声明和原名去重，同一来源可以有多条不同的投影。 */
    private record Origin(PsiClass source, String name) {}

    /** 生成成员所需的有序字段、手写组件和来源参数。 */
    record Plan(List<Field> fields, List<Parameter> extras, List<Source> sources, Map<String, PsiType> effective) {}

    /** 正在解析的类型构成当前路径，重复进入时放弃整条投影。 */
    private final Set<PsiClass> visiting = new HashSet<>();

    /** 同一目标多次引用同一来源时复用已解析的字段和失败结果。 */
    private final Map<PsiClass, Plan> resolved = new LinkedHashMap<>();

    /** 每次构造新的解析过程，以当前 PSI 快照为准。 */
    private ProjectionModel() {}

    /** 仅在目标有投影时返回生成计划。 */
    static @Nullable Plan resolve(PsiClass target) {
        var declarations = requests(target);
        return declarations.isEmpty() ? null : new ProjectionModel().read(target, declarations);
    }

    /** 从来源图递归读取有效字段，遇到回边时把失败传回调用方。 */
    private @Nullable Plan read(PsiClass target, @Nullable List<Request> knownRequests) {
        ProgressManager.checkCanceled();
        if (resolved.containsKey(target)) return resolved.get(target);
        if (!visiting.add(target)) return null;
        try {
            var declarations = knownRequests == null ? requests(target) : knownRequests;
            var plan = declarations.isEmpty()
                    ? new Plan(List.of(), List.of(), List.of(), declaredFields(target))
                    : project(target, declarations);
            resolved.put(target, plan);
            return plan;
        } finally {
            visiting.remove(target);
        }
    }

    /** 按源码书写顺序收集投影，每个容器在原位置展开。 */
    private static List<Request> requests(PsiClass target) {
        var modifiers = target.getModifierList();
        if (modifiers == null || target instanceof PsiCompiledElement) return List.of();
        var requests = new ArrayList<Request>();
        for (var annotation : modifiers.getAnnotations()) {
            Kind kind = kind(annotation);
            if (kind == null) continue;
            switch (kind) {
                case PICK, OMIT -> requests.add(new Request(annotation, annotation, kind));
                case PICKS -> addNested(requests, annotation, Kind.PICK);
                case OMITS -> addNested(requests, annotation, Kind.OMIT);
            }
        }
        return requests;
    }

    /** 仅解析短名命中的引用，确认用户源码实际引用的是 lombokplus 注解。 */
    private static @Nullable Kind kind(PsiAnnotation annotation) {
        var reference = annotation.getNameReferenceElement();
        if (reference == null) return null;
        String name = reference.getReferenceName();
        if (name == null) return null;
        var kind = switch (name) {
            case "Pick" -> Kind.PICK;
            case "Omit" -> Kind.OMIT;
            case "Picks" -> Kind.PICKS;
            case "Omits" -> Kind.OMITS;
            default -> null;
        };
        if (kind == null || !(reference.resolve() instanceof PsiClass type)) return null;
        return (ANNOTATION_PACKAGE + name).equals(type.getQualifiedName()) ? kind : null;
    }

    /** 容器只接受其声明允许的子注解；空数组允许编辑过程暂时没有选择。 */
    private static void addNested(List<Request> requests, PsiAnnotation container, Kind expected) {
        for (var value : values(attribute(container, VALUE))) {
            if (value instanceof PsiAnnotation child && kind(child) == expected) {
                // 未打开的文件会提供一份从 stub 生成的临时子注解，跳转应指向真实的容器位置。
                requests.add(new Request(child, child.isPhysical() ? child : container, expected));
            }
        }
    }

    /** 从注解的 stub 读参数值，避免补全或高亮时加载另一个文件的完整语法树。 */
    private static @Nullable PsiAnnotationMemberValue attribute(PsiAnnotation annotation, String name) {
        for (var pair : annotation.getParameterList().getAttributes()) {
            if (name.equals(pair.getAttributeName())) return pair.getDetachedValue();
        }
        return null;
    }

    /** 把一个注解属性统一成列表，兼容省略数组花括号的写法。 */
    private static List<PsiAnnotationMemberValue> values(@Nullable PsiAnnotationMemberValue value) {
        if (value instanceof PsiArrayInitializerMemberValue array) return List.of(array.getInitializers());
        return value == null ? List.of() : List.of(value);
    }

    /** 仅使用源码声明或实际字节码，不用增广 API 反查源码的字段。 */
    private static Map<String, PsiType> declaredFields(PsiClass source) {
        var result = new LinkedHashMap<String, PsiType>();
        if (source.isRecord()) {
            for (var component : source.getRecordComponents()) {
                result.put(component.getName(), arrayType(component.getType()));
            }
        } else if (source instanceof PsiExtensibleClass extensible) {
            for (var field : extensible.getOwnFields()) {
                if (!field.hasModifierProperty(PsiModifier.STATIC)) result.put(field.getName(), field.getType());
            }
        }
        return result;
    }

    /** 字段、访问器和工厂参数将 varargs 组件当作数组处理。 */
    static PsiType arrayType(PsiType type) {
        return type instanceof PsiEllipsisType ellipsis ? ellipsis.toArrayType() : type;
    }

    /** 合并来源，生成字段排在手写字段或组件之前。 */
    private @Nullable Plan project(PsiClass target, List<Request> requests) {
        var fields = new ArrayList<Field>();
        var sources = new ArrayList<Source>();
        var extras = new ArrayList<Parameter>();
        var declared = declaredFields(target);
        var generated = new LinkedHashMap<String, PsiType>();
        var origins = new HashSet<Origin>();
        if (target.isRecord()) {
            for (var component : target.getRecordComponents()) {
                extras.add(new Parameter(component.getName(), component.getType()));
            }
        }
        for (var request : requests) {
            if (!(attribute(request.annotation(), FROM) instanceof PsiClassObjectAccessExpression literal)
                    || !(literal.getOperand().getType() instanceof PsiClassType type)) return null;
            var source = type.resolve();
            if (source == null) return null;
            var upstream = read(source, null);
            if (upstream == null) return null;
            var available = upstream.effective();
            var selected = select(request, available);
            // Pick 至少要选中一个字段，Omit 可以有意排除全部字段。
            if (request.kind() == Kind.PICK && selected.isEmpty()) continue;
            // 先验证整条注解的类型，避免跳过它之前留下部分成员或工厂参数。
            if (selected.keySet().stream().map(available::get).anyMatch(fieldType ->
                    PsiTypesUtil.mentionsTypeParameters(fieldType, parameter -> isTypeParameterOf(parameter, source)))) {
                continue;
            }
            sources.add(new Source(type.rawType(), request.navigation()));
            for (var entry : selected.entrySet()) {
                String name = entry.getValue();
                PsiType fieldType = available.get(entry.getKey());
                if (target.isRecord() && (declared.containsKey(name)
                        || JavaPsiRecordUtil.ILLEGAL_RECORD_COMPONENT_NAMES.contains(name))) continue;
                if (generated.containsKey(name) || !origins.add(new Origin(source, entry.getKey()))) continue;
                generated.put(name, fieldType);
                fields.add(new Field(new Parameter(name, fieldType), request.navigation()));
            }
        }
        if (sources.isEmpty()) return null;
        // 普通类可以有其他手写实例字段，多级投影也能按原声明顺序读取它们。
        declared.forEach(generated::putIfAbsent);
        return new Plan(List.copyOf(fields), List.copyOf(extras), List.copyOf(sources), generated);
    }

    /** 类字面量没有类型实参，来源及其外层类型的未绑定类型变量不能进入生成成员。 */
    private static boolean isTypeParameterOf(PsiTypeParameter parameter, PsiClass source) {
        for (var candidate : PsiUtil.typeParametersIterable(source)) {
            if (candidate.equals(parameter)) return true;
        }
        return false;
    }

    /** Pick 以清单为序，Omit 以来源为序，排除规则始终按原名读取。 */
    private static Map<String, String> select(Request request, Map<String, PsiType> available) {
        boolean pick = request.kind() == Kind.PICK;
        var listed = readNames(request.annotation(), FIELDS, available, pick, false);
        if (pick) return listed;
        var aliases = readNames(request.annotation(), ALIAS, available, true, true);
        var retained = new LinkedHashMap<String, String>();
        for (String name : available.keySet()) {
            if (!listed.containsKey(name)) retained.put(name, aliases.getOrDefault(name, name));
        }
        return retained;
    }

    /** 忽略暂时无效的条目，别名的格式和标识符规则由编译器共用实现判定。 */
    private static Map<String, String> readNames(PsiAnnotation annotation, String attribute, Map<String, PsiType> available,
                                                 boolean allowAlias, boolean requireAlias) {
        var result = new LinkedHashMap<String, String>();
        for (var entry : values(attribute(annotation, attribute))) {
            if (!(entry instanceof PsiLiteralExpression literal) || !(literal.getValue() instanceof String value)) continue;
            boolean aliased = value.indexOf(ALIAS_SEPARATOR) >= 0;
            if ((!allowAlias && aliased) || (requireAlias && !aliased)) continue;
            try {
                var names = aliased ? Projection.parseAlias(value) : new Projection.Alias(value, value);
                if (available.containsKey(names.sourceName())) result.putIfAbsent(names.sourceName(), names.name());
            } catch (IllegalArgumentException ignored) {
                // 继续解析同一个注解中其他可用的字段，实际诊断由构建提供。
            }
        }
        return result;
    }
}
