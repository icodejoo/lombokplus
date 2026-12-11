package io.github.icodejoo.lombokplus;

import com.sun.tools.javac.code.Flags;
import com.sun.tools.javac.code.Symbol.ClassSymbol;
import com.sun.tools.javac.code.Symbol.RecordComponent;
import com.sun.tools.javac.code.Symbol.VarSymbol;
import com.sun.tools.javac.code.Type;
import com.sun.tools.javac.code.TypeTag;
import com.sun.tools.javac.model.JavacElements;
import com.sun.tools.javac.parser.ScannerFactory;
import com.sun.tools.javac.parser.Tokens.TokenKind;
import com.sun.tools.javac.tree.JCTree;
import com.sun.tools.javac.tree.JCTree.*;
import com.sun.tools.javac.tree.TreeCopier;
import com.sun.tools.javac.tree.TreeMaker;
import com.sun.tools.javac.util.Context;
import com.sun.tools.javac.util.List;
import com.sun.tools.javac.util.ListBuffer;
import com.sun.tools.javac.util.Names;
import com.sun.tools.javac.util.Position;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.NestingKind;
import lombok.core.AnnotationValues;
import lombok.core.HandlerPriority;
import lombok.core.Version;
import lombok.javac.JavacAnnotationHandler;
import lombok.javac.JavacNode;

import static io.github.icodejoo.lombokplus.Projection.*;
import static lombok.javac.handlers.JavacHandlerUtil.getGeneratedBy;
import static lombok.javac.handlers.JavacHandlerUtil.injectField;
import static lombok.javac.handlers.JavacHandlerUtil.injectMethod;
import static lombok.javac.handlers.JavacHandlerUtil.setGeneratedBy;
import static lombok.javac.handlers.JavacHandlerUtil.typeMatches;

/** 从 javac 的源码符号生成目标成员和 record 组件。 */
public final class JavacProjection {
    /**
     * 生成成员以最终名为准，同时保留原字段符号和直接来源的访问器。
     * @param name 目标成员的最终名
     * @param field 原始字段符号，提供类型信息
     * @param sourceGetter 工厂调用的来源访问器
     * @param targetGetter 在目标上生成的访问器
     */
    private record Selected(String name, VarSymbol field, String sourceGetter, String targetGetter) {}

    /** 目标已校验的来源、原有组件和可复用字段。 */
    private record Plan(java.util.List<Source> sources, Map<String, JCVariableDecl> extras,
                        Map<String, VarSymbol> effective) {}

    /** 单条展开后的投影注解。 */
    private record Request(JCAnnotation annotation, Mode mode) {}

    /** 一个来源类型和其按规则选择的字段。 */
    private record Source(ClassSymbol symbol, java.util.List<Selected> fields) {}

    /** 禁止实例化 javac 处理工具。 */
    private JavacProjection() {}

    /** 处理 Pick 注解。 */
    @HandlerPriority(-1)
    public static final class ForPick extends JavacAnnotationHandler<Pick> {
        /** 在首次回调时按声明顺序处理整个目标。 */
        @Override public void handle(AnnotationValues<Pick> values, JCAnnotation annotation, JavacNode node) {
            transform(annotation, node);
        }
    }

    /** 处理 Omit 注解。 */
    @HandlerPriority(-1)
    public static final class ForOmit extends JavacAnnotationHandler<Omit> {
        /** 在首次回调时按声明顺序处理整个目标。 */
        @Override public void handle(AnnotationValues<Omit> values, JCAnnotation annotation, JavacNode node) {
            transform(annotation, node);
        }
    }

    /** 处理 Picks 容器。 */
    @HandlerPriority(-1)
    public static final class ForPicks extends JavacAnnotationHandler<Picks> {
        /** 允许显式容器参与同一目标的字段选择。 */
        @Override public void handle(AnnotationValues<Picks> values, JCAnnotation annotation, JavacNode node) {
            transform(annotation, node);
        }
    }

    /** 处理 Omits 容器。 */
    @HandlerPriority(-1)
    public static final class ForOmits extends JavacAnnotationHandler<Omits> {
        /** 允许显式容器参与同一目标的字段选择。 */
        @Override public void handle(AnnotationValues<Omits> values, JCAnnotation annotation, JavacNode node) {
            transform(annotation, node);
        }
    }

    /** 首次处理目标时完成全部校验，再一次性注入成员。 */
    private static void transform(JCAnnotation trigger, JavacNode node) {
        JavacNode targetNode = node.up();
        if (!(targetNode.get() instanceof JCClassDecl target)) {
            node.addError(TARGET_KIND, trigger);
            return;
        }
        var requests = requests(target, trigger, node);
        if (requests.isEmpty()) return;
        String warning = lombokVersionWarning(Version.getVersion());
        if (warning != null) node.addWarning(warning, trigger);

        var context = node.getContext();
        var names = Names.instance(context);
        if (target.sym == null || target.sym.getNestingKind() == NestingKind.LOCAL) {
            node.addError(requests.getFirst().mode().message(LOCAL_TARGET), trigger);
            return;
        }
        var unit = (JCCompilationUnit) node.top().get();
        var resolution = new Resolution<Plan>();
        Plan plan = resolution.resolve(target.sym.getQualifiedName().toString(),
                () -> planMembers(target, unit, requests, trigger, node::addError, context, resolution));
        if (plan == null) return;
        var maker = TreeMaker.instance(context).forToplevel(unit).at(trigger.pos);
        injectMembers(targetNode, node, target, plan, maker, names);
    }

    /** 校验手写成员并按声明顺序计算有效字段，设计上不依赖其他 handler 是否已注入。 */
    private static Plan planMembers(JCClassDecl target, JCCompilationUnit unit, java.util.List<Request> requests,
                                    JCAnnotation firstAnnotation, BiConsumer<String, JCTree> report, Context context,
                                    Resolution<Plan> resolution) {
        var names = Names.instance(context);
        Mode mode = requests.getFirst().mode();
        if ((target.mods.flags & (Flags.INTERFACE | Flags.ENUM)) != 0) {
            report.accept(mode.message(TARGET_KIND), firstAnnotation);
            return null;
        }
        for (JCAnnotation annotation : target.mods.annotations) {
            String incompatible = annotationName(annotation);
            if (INCOMPATIBLE_ANNOTATIONS.contains(incompatible)) {
                report.accept(incompatibleAnnotation(mode, incompatible), annotation);
                return null;
            }
        }

        boolean record = target.sym.isRecord();
        var fields = new ArrayList<String>();
        var methods = new ArrayList<String>();
        var extras = new LinkedHashMap<String, JCVariableDecl>();
        for (JCTree member : target.defs) {
            // 其他目标可能已变换过。只用源码声明做校验，再从注解重新推导生成字段。
            if (getGeneratedBy(member) != null) continue;
            if (member instanceof JCVariableDecl field) {
                if (record && (field.mods.flags & Flags.RECORD) != 0) extras.put(field.name.toString(), field);
                else fields.add(field.name.toString());
            }
            if (member instanceof JCClassDecl type) fields.add(type.name.toString());
            if (member instanceof JCMethodDecl method) {
                if (method.name == names.init && (method.mods.flags & Flags.GENERATEDCONSTR) == 0) {
                    report.accept(mode.message(EXISTING_CONSTRUCTOR), firstAnnotation);
                    return null;
                }
                if (method.name.contentEquals(FROM)) {
                    report.accept(mode.message(EXISTING_FACTORY), firstAnnotation);
                    return null;
                }
                if (method.params.isEmpty()) methods.add(method.name.toString());
            }
        }

        var members = new Members<JCTree>(fields, methods, record);
        var sources = new ArrayList<Source>();
        var effective = new LinkedHashMap<String, VarSymbol>();
        for (Request request : requests) {
            Source source = readSource(request, unit, report, members, extras, record, context, resolution);
            if (source == null) return null;
            sources.add(source);
            for (Selected field : source.fields()) {
                // 下一级按这一层生成的名称查找，原始符号仍可用来取得精确的类型。
                effective.put(field.name(), field.field());
            }
        }
        effective.putAll(declaredFields(target.sym, target));
        return new Plan(sources, extras, effective);
    }

    /** 按带编译器绑定的全名识别注解，避免误认另一个包里的同名注解。 */
    private static String annotationName(JCAnnotation annotation) {
        Type type = annotation.annotationType.type;
        return type != null && type.tsym != null ? type.tsym.getQualifiedName().toString() : "";
    }

    /** 与编译器尚未绑定的局部类型也能匹配，以便定位目标类型诊断。 */
    private static boolean matches(Class<?> expected, String name, JavacNode node, JCAnnotation annotation) {
        return name.isEmpty() && node != null ? typeMatches(expected, node, annotation.annotationType)
                : name.equals(expected.getName());
    }

    /** 取全部投影声明，真实 handler 只由第一个外层投影注解触发。 */
    private static java.util.List<Request> requests(JCClassDecl target, JCAnnotation trigger, JavacNode node) {
        var result = new ArrayList<Request>();
        boolean first = true;
        for (JCAnnotation annotation : target.mods.annotations) {
            String name = annotationName(annotation);
            boolean pick = matches(Pick.class, name, node, annotation);
            boolean omit = matches(Omit.class, name, node, annotation);
            boolean picks = matches(Picks.class, name, node, annotation);
            boolean omits = matches(Omits.class, name, node, annotation);
            if (!(pick || omit || picks || omits)) continue;
            if (first && trigger != null && annotation != trigger) return java.util.List.of();
            first = false;
            Mode mode = pick || picks ? Mode.PICK : Mode.OMIT;
            if (pick || omit) {
                result.add(new Request(annotation, mode));
            } else {
                for (JCExpression element : elements(argument(annotation, VALUE))) {
                    if (element instanceof JCAnnotation child) result.add(new Request(child, mode));
                }
            }
        }
        return result;
    }

    /** 从来源自己的声明上下文递归读取有效字段，二进制类型直接读实际成员。 */
    private static Plan effectiveFields(ClassSymbol source, Context context, Resolution<Plan> resolution) {
        var tree = JavacElements.instance(context).getTreeAndTopLevel(source, null, null);
        var declaration = tree != null && tree.fst instanceof JCClassDecl type ? type : null;
        if (declaration != null) {
            var requests = requests(declaration, null, null);
            if (!requests.isEmpty()) {
                return planMembers(declaration, tree.snd, requests, requests.getFirst().annotation(),
                        (message, position) -> {}, context, resolution);
            }
        }
        return new Plan(java.util.List.of(), Map.of(), declaredFields(source, declaration));
    }

    /** 读取这一条注解，来源自身出错时仅在直接引用处报一条。 */
    private static Source readSource(Request request, JCCompilationUnit unit, BiConsumer<String, JCTree> report,
                                     Members<JCTree> members, Map<String, JCVariableDecl> extras, boolean record,
                                     Context context, Resolution<Plan> resolution) {
        JCExpression from = argument(request.annotation(), FROM);
        if (!(from instanceof JCFieldAccess literal) || literal.selected.type == null
                || literal.selected.type.isErroneous() || !(literal.selected.type.tsym instanceof ClassSymbol resolved)) {
            report.accept(request.mode().message(SOURCE_REQUIRED), from);
            return null;
        }
        // 重新按全名进入来源符号，避免反向文件顺序下拿到尚不完整的字段。
        String name = resolved.getQualifiedName().toString();
        var elements = JavacElements.instance(context);
        ClassSymbol source = elements.getTypeElement(name);
        if (source == null) {
            report.accept(request.mode().message(SOURCE_REQUIRED), from);
            return null;
        }
        Plan plan;
        try {
            plan = resolution.resolve(name, () -> effectiveFields(source, context, resolution));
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
        var fields = readFieldList(request, FIELDS, unit, context, report);
        if (fields == null) return null;
        var aliases = readFieldList(request, ALIAS, unit, context, report);
        if (aliases == null) return null;
        var selection = select(request.mode(), fields.values(), aliases.values(), available, name);
        if (selection.failure() != null) {
            var failure = selection.failure();
            report.accept(failure.message(), failure.entry().position(fields, aliases));
            return null;
        }
        var selected = new ArrayList<Selected>();
        for (Field field : selection.fields()) {
            VarSymbol symbol = available.get(field.sourceName());
            Type type = symbol.type;
            boolean primitiveBoolean = type.hasTag(TypeTag.BOOLEAN);
            String getter = accessor(field.name(), primitiveBoolean, record);
            var location = field.entry().position(fields, aliases);
            JCVariableDecl extra = extras.get(field.name());
            if (extra != null) {
                report.accept(request.mode().message(extraConflict(field.name())), field.aliased() ? location : extra);
                return null;
            }
            var conflict = members.add(name, field, getter, request.mode(), location);
            if (conflict != null) {
                report.accept(conflict.message(), conflict.site().position());
                return null;
            }
            if (source.type.allparams().stream().anyMatch(type::contains)) {
                report.accept(request.mode().message(TYPE_VARIABLE), location);
                return null;
            }
            selected.add(new Selected(field.name(), symbol, accessor(field.sourceName(), primitiveBoolean, source.isRecord()), getter));
        }
        return new Source(source, selected);
    }

    /** 源码按声明顺序读取，class record 按真实组件顺序读取，普通类保留进入顺序。 */
    private static Map<String, VarSymbol> declaredFields(ClassSymbol source, JCClassDecl declaration) {
        var fields = new LinkedHashMap<String, VarSymbol>();
        if (declaration != null) {
            for (JCTree member : declaration.defs) {
                if (member instanceof JCVariableDecl field && getGeneratedBy(field) == null) addInstanceField(fields, field.sym);
            }
        } else {
            // getEnclosedElements 会反转 members() 的迭代顺序，恢复 ClassReader 的进入顺序。
            for (var member : source.getEnclosedElements()) {
                if (member instanceof VarSymbol field && field.getKind() == ElementKind.FIELD) addInstanceField(fields, field);
            }
            if (source.isRecord()) {
                var components = new LinkedHashMap<String, VarSymbol>();
                for (RecordComponent component : source.getRecordComponents()) {
                    String name = component.name.toString();
                    if (fields.containsKey(name)) components.put(name, fields.get(name));
                }
                return components;
            }
        }
        return fields;
    }

    /** 跳过静态字段、编译器合成字段和没有有效符号的树。 */
    private static void addInstanceField(Map<String, VarSymbol> fields, VarSymbol field) {
        if (field != null && (field.flags() & (Flags.STATIC | Flags.SYNTHETIC)) == 0) {
            fields.put(field.name.toString(), field);
        }
    }

    /** 读取显式参数，缺失时让诊断落在整个注解上。 */
    private static JCExpression argument(JCAnnotation annotation, String key) {
        for (JCExpression argument : annotation.args) {
            if (argument instanceof JCAssign assign && assign.lhs.toString().equals(key)) return assign.rhs;
            if (key.equals(VALUE) && !(argument instanceof JCAssign)) return argument;
        }
        return annotation;
    }

    /** 统一注解数组和省略花括号的单值写法。 */
    private static List<JCExpression> elements(JCExpression expression) {
        if (expression instanceof JCNewArray array) return array.elems;
        return List.of(expression);
    }

    /** 把注解清单解码为字符串，并保留每个字面量的 javac 树供诊断使用。 */
    private static FieldList<JCExpression> readFieldList(Request request, String key, JCCompilationUnit unit,
                                                        Context context, BiConsumer<String, JCTree> report) {
        var expression = argument(request.annotation(), key);
        boolean alias = ALIAS.equals(key);
        // 只有 Omit 读取 alias 参数。省略时交给选择器一份空清单。
        if (alias && (request.mode() == Mode.PICK || expression == request.annotation())) {
            return new FieldList<>(expression, java.util.List.of(), java.util.List.of());
        }
        var entries = elements(expression);
        var values = new ArrayList<String>();
        for (var entry : entries) {
            if (!(entry instanceof JCLiteral literal) || !(literal.getValue() instanceof String value)
                    || ((alias || value.indexOf(ALIAS_SEPARATOR) >= 0) && !isSingleLiteral(literal, unit, context))) {
                report.accept(request.mode().message(alias ? ALIAS_LITERAL_REQUIRED : FIELD_LITERAL_REQUIRED), entry);
                return null;
            }
            values.add(value);
        }
        return new FieldList<>(expression, entries, values);
    }

    /**
     * javac 在注解处理前可能把字符串拼接折叠成一个 JCLiteral。用它自己的词法器重读该位置，
     * 只接受一个字符串 token，保证别名与 ECJ 一样必须来自单个字面量。复用词法器也能正确处理
     * 文本块和 Unicode 转义。没有起始位置的合成节点无法回读源码，直接接受。
     * 只有结束偏移缺失时，继续读到注解语法允许的分隔符，仍能识别源码中的拼接。
     */
    private static boolean isSingleLiteral(JCLiteral literal, JCCompilationUnit unit, Context context) {
        int start = literal.getStartPosition();
        if (start == Position.NOPOS) return true;
        int end = unit.endPositions == null ? Position.NOPOS : literal.getEndPosition(unit.endPositions);
        CharSequence contents;
        try {
            contents = unit.sourcefile.getCharContent(true);
        } catch (IOException failure) {
            throw new UncheckedIOException("无法读取别名字面量的源码", failure);
        }
        // 词法器的 CharBuffer 重载可能把原始 limit 当成切片长度，因此传入独立的字符串。
        String spelling = contents.subSequence(start, end > start ? end : contents.length()).toString();
        var scanner = ScannerFactory.instance(context).newScanner(spelling, false);
        scanner.nextToken();
        if (scanner.token().kind != TokenKind.STRINGLITERAL) return false;
        scanner.nextToken();
        return switch (scanner.token().kind) {
            case EOF, COMMA, RBRACE, RPAREN -> true;
            default -> false;
        };
    }

    /** 注册字段、访问器及构造器，最后生成工厂。 */
    private static void injectMembers(JavacNode node, JavacNode annotation, JCClassDecl target, Plan plan,
                                      TreeMaker maker, Names names) {
        boolean record = target.sym.isRecord();
        var declaredFields = new ListBuffer<JCTree>();
        var params = new ListBuffer<JCVariableDecl>();
        var assignments = new ListBuffer<JCStatement>();
        var components = new ListBuffer<RecordComponent>();
        long fieldFlags = Flags.PRIVATE | Flags.FINAL | (record ? Flags.RECORD : 0);
        for (Source source : plan.sources()) {
            for (Selected selected : source.fields()) {
                VarSymbol original = selected.field();
                var name = names.fromString(selected.name());
                Type type = original.type.stripMetadataIfNeeded();
                var field = maker.VarDef(maker.Modifiers(fieldFlags), name, maker.Type(type), null);
                injectField(node, field);
                setGeneratedBy(field, annotation);
                declaredFields.add(field);
                var getter = maker.MethodDef(maker.Modifiers(Flags.PUBLIC), names.fromString(selected.targetGetter()),
                        maker.Type(type), List.nil(), List.nil(), List.nil(),
                        maker.Block(0, List.of(maker.Return(maker.Select(maker.Ident(names._this), name)))), null);
                injectMethod(node, getter);
                setGeneratedBy(getter, annotation);
                if (record) {
                    var component = target.sym.createRecordComponent(null, new TreeCopier<>(maker).copy(field), field.sym);
                    component.accessor = getter.sym;
                    components.add(component);
                } else {
                    params.add(maker.VarDef(maker.Modifiers(Flags.PARAMETER), name, maker.Type(type), null));
                    assignments.add(maker.Exec(maker.Assign(maker.Select(maker.Ident(names._this), name), maker.Ident(name))));
                }
            }
        }
        // injectField 将每个字段插到前面，恢复生成字段的声明顺序。
        var ordered = declaredFields.toList();
        target.defs = target.defs.diff(ordered).prependList(ordered);
        if (record) {
            extendCanonicalConstructor(target, plan.extras(), components, maker, names);
        } else {
            var constructor = maker.MethodDef(maker.Modifiers(Flags.PUBLIC), names.init, null, List.nil(),
                    params.toList(), List.nil(), maker.Block(0, assignments.toList()), null);
            injectMethod(node, constructor);
            setGeneratedBy(constructor, annotation);
        }
        node.rebuild();
        injectFactory(node, annotation, target, plan, maker, names);
    }

    /** 扩展 javac 的隐式规范构造器，保留原有参数、注解、varargs 和编译器的字段赋值逻辑。 */
    private static void extendCanonicalConstructor(JCClassDecl target, Map<String, JCVariableDecl> extras,
                                                   ListBuffer<RecordComponent> components, TreeMaker maker, Names names) {
        if (components.isEmpty()) return;
        JCMethodDecl constructor = (JCMethodDecl) target.defs.stream()
                .filter(member -> member instanceof JCMethodDecl method && method.name == names.init)
                .findFirst().orElseThrow();
        var parameters = new ListBuffer<JCVariableDecl>();
        for (RecordComponent component : components) {
            var parameter = new VarSymbol(Flags.GENERATED_MEMBER | Flags.PARAMETER | Flags.RECORD,
                    component.name, component.type, constructor.sym);
            parameters.add(maker.VarDef(parameter, null));
        }
        if (extras.isEmpty()) {
            // 与原先空 record 上显式生成的公开构造器保持一致。
            constructor.mods.flags = (constructor.mods.flags & ~Flags.AccessFlags) | Flags.PUBLIC;
            constructor.sym.flags_field = (constructor.sym.flags_field & ~Flags.AccessFlags) | Flags.PUBLIC;
        }
        constructor.params = constructor.params.prependList(parameters.toList());
        constructor.sym.params = constructor.sym.params.prependList(parameters.toList().map(parameter -> parameter.sym));
        var signature = constructor.sym.type.asMethodType();
        signature.argtypes = signature.argtypes.prependList(parameters.toList().map(parameter -> parameter.sym.type));
        for (JCVariableDecl extra : extras.values()) components.add(target.sym.getRecordComponent(extra.sym));
        target.sym.setRecordComponents(components.toList());
    }

    /** 工厂在任一来源为空时返回 null，其余参数直接交给规范构造器。 */
    private static void injectFactory(JavacNode node, JavacNode annotation, JCClassDecl target, Plan plan,
                                      TreeMaker maker, Names names) {
        var params = new ListBuffer<JCVariableDecl>();
        var body = new ListBuffer<JCStatement>();
        var reads = new ListBuffer<JCStatement>();
        var args = new ListBuffer<JCExpression>();
        var usedNames = new HashSet<>(plan.extras().keySet());
        int parameterIndex = 0;
        for (Source source : plan.sources()) {
            var name = names.fromString(parameterName(parameterIndex++, usedNames));
            params.add(maker.VarDef(maker.Modifiers(Flags.PARAMETER), name, maker.QualIdent(source.symbol()), null));
            var nil = maker.Literal(TypeTag.BOT, null);
            body.add(maker.If(maker.Binary(JCTree.Tag.EQ, maker.Ident(name), nil),
                    maker.Return(maker.Literal(TypeTag.BOT, null)), null));
            for (Selected field : source.fields()) {
                // 先赋给有类型的变量，避免 javac 对位置相同的构造器实参复用推测类型。
                var call = maker.Apply(List.nil(),
                        maker.Select(maker.Ident(name), names.fromString(field.sourceGetter())), List.nil());
                var local = names.fromString(readName(args.size(), usedNames));
                reads.add(maker.VarDef(maker.Modifiers(Flags.FINAL), local,
                        maker.Type(field.field().type.stripMetadataIfNeeded()), call));
                args.add(maker.Ident(local));
            }
        }
        for (JCVariableDecl extra : plan.extras().values()) {
            params.add(maker.VarDef(maker.Modifiers(Flags.PARAMETER), extra.name,
                    maker.Type(extra.sym.type.stripMetadataIfNeeded()), null));
            args.add(maker.Ident(extra.name));
        }
        body.addAll(reads);
        var typeParameters = target.sym.isRecord() ? new TreeCopier<>(maker).copy(target.typarams)
                : List.<JCTypeParameter>nil();
        body.add(maker.Return(maker.NewClass(null, List.nil(), factoryType(target, typeParameters, maker), args.toList(), null)));
        var factory = maker.MethodDef(maker.Modifiers(Flags.PUBLIC | Flags.STATIC), names.fromString(FROM),
                factoryType(target, typeParameters, maker), typeParameters, params.toList(), List.nil(),
                maker.Block(0, body.toList()), null);
        injectMethod(node, factory);
        setGeneratedBy(factory, annotation);
    }

    /** 泛型 record 的静态工厂声明同样的类型参数，并用它们实例化目标。 */
    private static JCExpression factoryType(JCClassDecl target, List<JCTypeParameter> parameters, TreeMaker maker) {
        var type = maker.QualIdent(target.sym);
        return parameters.isEmpty() ? type : maker.TypeApply(type, parameters.map(parameter -> maker.Ident(parameter.name)));
    }
}
