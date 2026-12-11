package io.github.icodejoo.lombokplus;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import lombok.AccessLevel;
import lombok.core.AnnotationValues;
import lombok.core.HandlerPriority;
import lombok.core.Version;
import lombok.eclipse.Eclipse;
import lombok.eclipse.EclipseAnnotationHandler;
import lombok.eclipse.EclipseNode;
import lombok.eclipse.handlers.HandleConstructor;
import lombok.eclipse.handlers.HandleGetter;
import org.eclipse.jdt.internal.compiler.ast.*;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.core.compiler.CharOperation;

import static io.github.icodejoo.lombokplus.Projection.*;
import static lombok.eclipse.handlers.EclipseHandlerUtil.copyType;
import static lombok.eclipse.handlers.EclipseHandlerUtil.copyTypeParams;
import static lombok.eclipse.handlers.EclipseHandlerUtil.injectField;
import static lombok.eclipse.handlers.EclipseHandlerUtil.injectMethod;
import static lombok.eclipse.handlers.EclipseHandlerUtil.isGenerated;
import static lombok.eclipse.handlers.EclipseHandlerUtil.setGeneratedBy;
import static lombok.eclipse.handlers.EclipseHandlerUtil.typeMatches;

/** 在 ECJ 建立目标类型绑定之前填入组件或类成员。 */
public final class EclipseProjection {
    /** 基本类型 boolean 的源码标记。 */
    private static final char[] BOOLEAN = "boolean".toCharArray();

    /** 有效字段的原始类型树和导入上下文。 */
    private record SourceField(EcjProjectionSource owner, AbstractVariableDeclaration declaration) {}

    /** 目标已校验的来源、原有组件和可供下一级复用的字段。 */
    private record Plan(List<Source> sources, Map<String, RecordComponent> extras, Map<String, SourceField> effective) {}

    /** 单条展开后的投影注解。 */
    private record Request(Annotation annotation, Mode mode) {}

    /** 字段名称、限定后的类型及两个访问器。 */
    private record Selected(String name, TypeReference type, String sourceGetter, String targetGetter, SourceField origin) {}

    /** 一个来源类型和其按规则选择的字段。 */
    private record Source(TypeReference type, List<Selected> fields) {}

    /** 禁止实例化 ECJ 处理工具。 */
    private EclipseProjection() {}

    /** 处理 Pick 注解。 */
    @HandlerPriority(-1)
    public static final class ForPick extends EclipseAnnotationHandler<Pick> {
        /** 在首次回调时按声明顺序处理整个目标。 */
        @Override public void handle(AnnotationValues<Pick> values, Annotation annotation, EclipseNode node) {
            transform(annotation, node);
        }
    }

    /** 处理 Omit 注解。 */
    @HandlerPriority(-1)
    public static final class ForOmit extends EclipseAnnotationHandler<Omit> {
        /** 在首次回调时按声明顺序处理整个目标。 */
        @Override public void handle(AnnotationValues<Omit> values, Annotation annotation, EclipseNode node) {
            transform(annotation, node);
        }
    }

    /** 处理 Picks 容器。 */
    @HandlerPriority(-1)
    public static final class ForPicks extends EclipseAnnotationHandler<Picks> {
        /** 允许显式容器参与同一目标的字段选择。 */
        @Override public void handle(AnnotationValues<Picks> values, Annotation annotation, EclipseNode node) {
            transform(annotation, node);
        }
    }

    /** 处理 Omits 容器。 */
    @HandlerPriority(-1)
    public static final class ForOmits extends EclipseAnnotationHandler<Omits> {
        /** 允许显式容器参与同一目标的字段选择。 */
        @Override public void handle(AnnotationValues<Omits> values, Annotation annotation, EclipseNode node) {
            transform(annotation, node);
        }
    }

    /** 首次回调完成全部校验，再一次性注入成员。 */
    private static void transform(Annotation trigger, EclipseNode node) {
        EclipseNode targetNode = node.up();
        if (!(targetNode.get() instanceof TypeDeclaration target)) return;
        var requests = requests(target, trigger, targetNode);
        if (requests.isEmpty()) return;
        String warning = lombokVersionWarning(Version.getVersion());
        if (warning != null) node.addWarning(warning, trigger.sourceStart, trigger.sourceEnd);

        var owner = EcjProjectionSource.current(targetNode);
        var resolution = new Resolution<Plan>();
        Plan plan = resolution.resolve(owner.qualifiedName(), () ->
                planMembers(owner, targetNode, requests, trigger, (message, position) -> error(node, message, position), resolution));
        if (plan == null) return;
        var selected = plan.sources().stream().flatMap(source -> source.fields().stream()).toList();
        if (target.isRecord()) {
            injectComponents(target, selected, plan.extras(), trigger);
        } else {
            injectClassMembers(targetNode, target, selected, node);
        }
        injectFactory(targetNode, target, plan, trigger);
    }

    /** 用来源文件自己的声明校验成员，并计算尚未生成的有效字段。 */
    private static Plan planMembers(EcjProjectionSource owner, EclipseNode targetNode, List<Request> requests,
                                    Annotation firstAnnotation, BiConsumer<String, ASTNode> report,
                                    Resolution<Plan> resolution) {
        TypeDeclaration target = owner.declaration();
        Mode mode = requests.getFirst().mode();
        if (!target.isRecord() && TypeDeclaration.kind(target.modifiers) != TypeDeclaration.CLASS_DECL) {
            report.accept(mode.message(TARGET_KIND), firstAnnotation);
            return null;
        }
        if ((target.bits & ASTNode.IsLocalType) != 0) {
            report.accept(mode.message(LOCAL_TARGET), firstAnnotation);
            return null;
        }
        for (Annotation annotation : target.annotations) {
            for (String incompatible : INCOMPATIBLE_ANNOTATIONS) {
                if (typeMatches(incompatible, targetNode, annotation.type)) {
                    report.accept(incompatibleAnnotation(mode, incompatible), annotation);
                    return null;
                }
            }
        }

        var fields = new ArrayList<String>();
        var methods = new ArrayList<String>();
        var extras = new LinkedHashMap<String, RecordComponent>();
        if (target.recordComponents != null) {
            for (var extra : target.recordComponents) {
                // 同一文件里其他目标的 handler 可能已运行，重新推导时只取原始声明。
                if (!isGenerated(extra)) extras.put(new String(extra.name), extra);
            }
        }
        if (target.fields != null) {
            for (var field : target.fields) {
                if (field.name != null && !isGenerated(field) && !extras.containsKey(new String(field.name))) {
                    fields.add(new String(field.name));
                }
            }
        }
        if (target.memberTypes != null) {
            for (var member : target.memberTypes) fields.add(new String(member.name));
        }
        if (target.methods != null) {
            for (var method : target.methods) {
                if (isGenerated(method)) continue;
                if (method.isConstructor() && !method.isDefaultConstructor()) {
                    report.accept(mode.message(EXISTING_CONSTRUCTOR), firstAnnotation);
                    return null;
                }
                if (!method.isMethod()) continue;
                String name = new String(method.selector);
                if (name.equals(FROM)) {
                    report.accept(mode.message(EXISTING_FACTORY), firstAnnotation);
                    return null;
                }
                if (method.arguments == null || method.arguments.length == 0) methods.add(name);
            }
        }

        var members = new Members<ASTNode>(fields, methods, target.isRecord());
        var sources = new ArrayList<Source>();
        var effective = new LinkedHashMap<String, SourceField>();
        for (Request request : requests) {
            Source source = readSource(owner, request, report, members, extras, target.isRecord(), resolution);
            if (source == null) return null;
            sources.add(source);
            for (Selected field : source.fields()) {
                // 源码中的投影成员可能尚未注入，下一级仍可按最终名取得原始类型和导入上下文。
                effective.put(field.name(), field.origin());
            }
        }
        effective.putAll(declaredFields(owner));
        return new Plan(sources, extras, effective);
    }

    /** 识别首次回调并按目标的注解声明顺序展开容器。 */
    private static List<Request> requests(TypeDeclaration target, Annotation trigger, EclipseNode node) {
        var result = new ArrayList<Request>();
        if (target.annotations == null) return result;
        boolean first = true;
        for (Annotation annotation : target.annotations) {
            boolean pick = typeMatches(Pick.class, node, annotation.type);
            boolean omit = typeMatches(Omit.class, node, annotation.type);
            boolean picks = typeMatches(Picks.class, node, annotation.type);
            boolean omits = typeMatches(Omits.class, node, annotation.type);
            if (!(pick || omit || picks || omits)) continue;
            if (first && trigger != null && annotation != trigger) return List.of();
            first = false;
            Mode mode = pick || picks ? Mode.PICK : Mode.OMIT;
            if (pick || omit) {
                result.add(new Request(annotation, mode));
            } else {
                for (Expression element : elements(argument(annotation, VALUE))) {
                    if (element instanceof Annotation child) result.add(new Request(child, mode));
                }
            }
        }
        return result;
    }

    /** 从来源自己的注解和原始成员推导已校验的有效字段。 */
    private static Plan effectiveFields(EcjProjectionSource source, Resolution<Plan> resolution) {
        TypeDeclaration declaration = source.declaration();
        if (declaration.annotations != null) {
            var node = source.declarationNode();
            var requests = requests(declaration, null, node);
            if (!requests.isEmpty()) {
                return planMembers(source, node, requests, requests.getFirst().annotation(), (message, position) -> {}, resolution);
            }
        }
        return new Plan(List.of(), Map.of(), declaredFields(source));
    }

    /** 用来源文件里的导入上下文保存每个声明字段。 */
    private static Map<String, SourceField> declaredFields(EcjProjectionSource source) {
        var fields = new LinkedHashMap<String, SourceField>();
        source.fields().forEach((name, field) -> fields.put(name, new SourceField(source, field)));
        return fields;
    }

    /** 读取所选字段，在其原始声明的导入上下文中限定类型。 */
    private static Source readSource(EcjProjectionSource owner, Request request, BiConsumer<String, ASTNode> report,
                                     Members<ASTNode> members, Map<String, RecordComponent> extras, boolean record,
                                     Resolution<Plan> resolution) {
        Expression from = argument(request.annotation(), FROM);
        if (!(from instanceof ClassLiteralAccess literal)) {
            report.accept(request.mode().message(SOURCE_REQUIRED), from);
            return null;
        }
        EcjProjectionSource source;
        try {
            source = owner.read(literal.type);
        } catch (IOException failure) {
            report.accept(request.mode().message(SOURCE_REQUIRED), from);
            return null;
        } catch (IllegalArgumentException failure) {
            report.accept(request.mode().message(failure.getMessage()), from);
            return null;
        }
        if (source == null) return null;
        String name = source.qualifiedName();
        Plan plan;
        try {
            plan = resolution.resolve(name, () -> effectiveFields(source, resolution));
        } catch (Cycle cycle) {
            if (!resolution.atRoot()) throw cycle;
            report.accept(request.mode().message(resolution.sourceError(name, cycle)), from);
            return null;
        }
        if (plan == null) {
            report.accept(request.mode().message(resolution.sourceError(name, null)), from);
            return null;
        }

        var available = plan.effective();
        var fields = readFieldList(request, FIELDS, report);
        if (fields == null) return null;
        var aliases = readFieldList(request, ALIAS, report);
        if (aliases == null) return null;
        var selection = select(request.mode(), fields.values(), aliases.values(), available, name);
        if (selection.failure() != null) {
            var failure = selection.failure();
            report.accept(failure.message(), failure.entry().position(fields, aliases));
            return null;
        }
        var selected = new ArrayList<Selected>();
        for (Field field : selection.fields()) {
            var origin = available.get(field.sourceName());
            TypeReference original = origin.declaration().type;
            boolean primitiveBoolean = original.isBaseTypeReference() && original.dimensions() == 0
                    && CharOperation.equals(original.getLastToken(), BOOLEAN);
            String getter = accessor(field.name(), primitiveBoolean, record);
            var location = field.entry().position(fields, aliases);
            RecordComponent extra = extras.get(field.name());
            if (extra != null) {
                report.accept(request.mode().message(extraConflict(field.name())), field.aliased() ? location : extra);
                return null;
            }
            var conflict = members.add(name, field, getter, request.mode(), location);
            if (conflict != null) {
                report.accept(conflict.message(), conflict.site().position());
                return null;
            }
            try {
                selected.add(new Selected(field.name(), origin.owner().qualify(original, request.annotation()),
                        accessor(field.sourceName(), primitiveBoolean, source.isRecord()), getter, origin));
            } catch (IllegalArgumentException failure) {
                report.accept(request.mode().message(failure.getMessage()), location);
                return null;
            }
        }
        return new Source(source.typeReference(request.annotation()), selected);
    }

    /** 读取注解参数，缺失时令诊断落在整个注解上。 */
    private static Expression argument(Annotation annotation, String key) {
        for (MemberValuePair pair : annotation.memberValuePairs()) {
            if (key.equals(new String(pair.name))) return pair.value;
        }
        return annotation;
    }

    /** 统一注解数组和省略花括号的单值写法。 */
    private static Expression[] elements(Expression expression) {
        if (!(expression instanceof ArrayInitializer array)) return new Expression[] {expression};
        return array.expressions == null ? new Expression[0] : array.expressions;
    }

    /** 从当前源码或辅助解析的源码提取清单，定位时使用同一个 ECJ 字面量节点。 */
    private static FieldList<Expression> readFieldList(Request request, String key, BiConsumer<String, ASTNode> report) {
        var expression = argument(request.annotation(), key);
        boolean alias = ALIAS.equals(key);
        // 只有 Omit 读取 alias 参数。省略时交给选择器一份空清单。
        if (alias && (request.mode() == Mode.PICK || expression == request.annotation())) {
            return new FieldList<>(expression, List.of(), List.of());
        }
        var entries = elements(expression);
        var values = new ArrayList<String>();
        for (var entry : entries) {
            if (!(entry instanceof StringLiteral string) || string instanceof ExtendedStringLiteral
                    || string instanceof StringLiteralConcatenation) {
                report.accept(request.mode().message(alias ? ALIAS_LITERAL_REQUIRED : FIELD_LITERAL_REQUIRED), entry);
                return null;
            }
            values.add(new String(string.source()));
        }
        return new FieldList<>(expression, List.of(entries), values);
    }

    /** 以 ECJ 的闭区间上报诊断，供 jdtls 标注整个字面量。 */
    private static void error(EclipseNode node, String message, ASTNode position) {
        int start = position instanceof RecordComponent extra ? extra.declarationSourceStart : position.sourceStart;
        int end = position instanceof Annotation annotation ? annotation.declarationSourceEnd : position.sourceEnd;
        node.addError(message, start, end);
    }

    /** 打包 ECJ 使用的起止偏移。 */
    static long position(ASTNode source) {
        return ((long) source.sourceStart << 32) | source.sourceEnd;
    }

    /** 只写 record 组件，字段、访问器和规范构造器由 ECJ 在绑定时派生。 */
    private static void injectComponents(TypeDeclaration target, List<Selected> selected,
                                         Map<String, RecordComponent> extras, Annotation annotation) {
        if (selected.isEmpty()) return;
        var components = new RecordComponent[selected.size() + extras.size()];
        for (int index = 0; index < selected.size(); index++) {
            Selected field = selected.get(index);
            var component = new RecordComponent(field.name().toCharArray(), position(annotation), field.type(), 0);
            component.declarationSourceStart = annotation.sourceStart;
            component.declarationSourceEnd = component.declarationEnd = annotation.sourceEnd;
            components[index] = setGeneratedBy(component, annotation);
        }
        int index = selected.size();
        for (var extra : extras.values()) components[index++] = extra;
        target.recordComponents = components;
    }

    /** 注入私有 final 字段，复用 Lombok 的 getter 和构造器生成逻辑。 */
    private static void injectClassMembers(EclipseNode targetNode, TypeDeclaration target, List<Selected> selected,
                                           EclipseNode annotationNode) {
        ASTNode annotation = annotationNode.get();
        var fields = new ArrayList<EclipseNode>();
        var getter = new HandleGetter();
        for (Selected item : selected) {
            var field = new FieldDeclaration(item.name().toCharArray(), annotation.sourceStart, annotation.sourceEnd);
            field.declarationSourceStart = annotation.sourceStart;
            field.declarationSourceEnd = field.declarationEnd = annotation.sourceEnd;
            field.modifiers = ClassFileConstants.AccPrivate | ClassFileConstants.AccFinal;
            field.type = item.type();
            EclipseNode fieldNode = injectField(targetNode, setGeneratedBy(field, annotation));
            fields.add(fieldNode);
            injectMethod(targetNode, getter.createGetter(target, fieldNode, item.targetGetter(),
                    ClassFileConstants.AccPublic, annotation, false, List.of()));
        }
        injectMethod(targetNode, HandleConstructor.createConstructor(
                AccessLevel.PUBLIC, targetNode, fields, false, annotationNode, List.of()));
    }

    /** 生成按来源顺序判空、取值和构造目标的静态工厂。 */
    private static void injectFactory(EclipseNode targetNode, TypeDeclaration target, Plan plan,
                                      Annotation annotation) {
        var sources = plan.sources();
        long position = position(annotation);
        int start = annotation.sourceStart;
        int end = annotation.sourceEnd;
        var method = new MethodDeclaration(target.compilationResult);
        method.selector = FROM.toCharArray();
        method.modifiers = ClassFileConstants.AccPublic | ClassFileConstants.AccStatic;
        if (target.isRecord()) method.typeParameters = copyTypeParams(target.typeParameters, annotation);
        method.returnType = factoryType(target, method.typeParameters, position);
        method.sourceStart = method.declarationSourceStart = method.bodyStart = start;
        method.sourceEnd = method.declarationSourceEnd = method.bodyEnd = end;
        method.bits |= Eclipse.ECLIPSE_DO_NOT_TOUCH_FLAG;
        method.arguments = new Argument[sources.size() + plan.extras().size()];
        var usedNames = new HashSet<>(plan.extras().keySet());
        var statements = new ArrayList<Statement>();
        var arguments = new ArrayList<Expression>();
        for (int index = 0; index < sources.size(); index++) {
            Source source = sources.get(index);
            char[] parameter = parameterName(index, usedNames).toCharArray();
            method.arguments[index] = new Argument(parameter, position, source.type(), 0);
            var condition = new EqualExpression(new SingleNameReference(parameter, position),
                    new NullLiteral(start, end), OperatorIds.EQUAL_EQUAL);
            statements.add(new IfStatement(condition, new ReturnStatement(new NullLiteral(start, end), start, end), start, end));
            for (Selected field : source.fields()) {
                var read = new MessageSend();
                read.receiver = new SingleNameReference(parameter, position);
                read.selector = field.sourceGetter().toCharArray();
                read.nameSourcePosition = position;
                read.sourceStart = start;
                read.sourceEnd = end;
                arguments.add(read);
            }
        }
        int index = sources.size();
        for (var extra : plan.extras().values()) {
            var type = copyType(extra.type, annotation);
            type.bits &= ~ASTNode.IsVarArgs;
            method.arguments[index++] = new Argument(extra.name, position, type, 0);
            arguments.add(new SingleNameReference(extra.name, position));
        }
        var constructor = new AllocationExpression();
        constructor.type = factoryType(target, method.typeParameters, position);
        constructor.arguments = arguments.toArray(Expression[]::new);
        constructor.sourceStart = start;
        constructor.sourceEnd = end;
        statements.add(new ReturnStatement(constructor, start, end));
        method.statements = statements.toArray(Statement[]::new);
        injectMethod(targetNode, setGeneratedBy(method, annotation));
    }

    /** 为泛型 record 的返回类型和构造表达式创建各自的参数化类型树。 */
    private static TypeReference factoryType(TypeDeclaration target, TypeParameter[] parameters, long position) {
        if (parameters == null || parameters.length == 0) return new SingleTypeReference(target.name, position);
        var arguments = new TypeReference[parameters.length];
        for (int index = 0; index < arguments.length; index++) {
            arguments[index] = new SingleTypeReference(parameters[index].name, position);
        }
        return new ParameterizedSingleTypeReference(target.name, arguments, 0, position);
    }
}
