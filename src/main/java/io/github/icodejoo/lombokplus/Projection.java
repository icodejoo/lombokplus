package io.github.icodejoo.lombokplus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import javax.lang.model.SourceVersion;

/**
 * 两个编译器共用的字段选择、成员校验和访问器命名规则。
 * 本类由 {@code idea-plugin} 直接编译共用，只能依赖 JDK 标准库，不得引用 javac、Lombok 或 ECJ 的类。
 */
final class Projection {
    /** 注解的来源参数与生成的工厂方法共享的名称。 */
    static final String FROM = "from";
    /** 注解的字段清单参数。 */
    static final String FIELDS = "fields";
    /** Omit 单独声明保留字段别名的参数。 */
    static final String ALIAS = "alias";
    /** 可重复注解容器的数组参数。 */
    static final String VALUE = "value";
    /** 目标类型诊断。 */
    static final String TARGET_KIND = "目标必须是普通 class 或 record";
    /** 静态工厂中读取来源访问器的局部变量前缀。 */
    private static final String READ_PARAMETER = "value";
    /** 静态工厂中的来源参数前缀。 */
    private static final String SOURCE_PARAMETER = "source";
    /** 合并后源和目标都有同名 record 组件时的修改提示。 */
    private static final String EXTRA_CONFLICT = "请改用 @Pick 的 fields 取该字段，或给额外组件改名";
    /** 无法读取来源类型的诊断。 */
    static final String SOURCE_REQUIRED = "from 必须指向可读取的类型";
    /** ECJ 在构建类型绑定前无法读取二进制字段时的诊断。 */
    static final String ECJ_SOURCE_REQUIRED = "ECJ 找不到来源源码或可读取的 class 文件，请确认来源在 Java 工程或编译器 JVM 类路径中";
    /** 局部类型诊断。 */
    static final String LOCAL_TARGET = "暂不支持局部类型";
    /** 经过两个编译器及 jdtls 验证的 Lombok 版本。 */
    static final String TESTED_LOMBOK_VERSION = "1.18.48";
    /** 已知会与投影成员生成冲突的 Lombok 注解。 */
    static final List<String> INCOMPATIBLE_ANNOTATIONS = List.of(
            "lombok.Builder", "lombok.experimental.SuperBuilder", "lombok.Value", "lombok.With",
            "lombok.AllArgsConstructor", "lombok.NoArgsConstructor", "lombok.RequiredArgsConstructor");
    /** 字段清单表达式诊断。 */
    static final String FIELD_LITERAL_REQUIRED = "fields 必须使用字符串字面量";
    /** 别名清单表达式诊断。 */
    static final String ALIAS_LITERAL_REQUIRED = "alias 必须使用字符串字面量";
    /** 别名只允许用一个冒号把来源名和生成名分开。 */
    static final char ALIAS_SEPARATOR = ':';
    /** 格式不完整的别名使用同一条诊断。 */
    private static final String ALIAS_FORMAT = "别名必须使用「原名:新名」格式，只能有一个冒号且两侧不能为空";
    /** Java 禁止用这些 Object 方法名声明 record 组件。 */
    private static final Set<String> RESERVED_COMPONENT_NAMES =
            Set.of("clone", "finalize", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait");
    /** 无法从原始类字面量绑定类型参数时的诊断。 */
    static final String TYPE_VARIABLE = "暂不支持引用来源类型参数的字段";
    /** 目标已有工厂方法时的诊断。 */
    static final String EXISTING_FACTORY = "目标已有手写的 from 方法";
    /** 构造器冲突诊断。 */
    static final String EXISTING_CONSTRUCTOR = "目标已有手写的构造器";
    /** JavaBean 布尔访问器前缀。 */
    private static final String IS = "is";

    /** 禁止实例化规则类。 */
    private Projection() {}

    /** 决定按白名单保留还是按黑名单排除。 */
    enum Mode {
        /** 按给出的字段顺序选择。 */
        PICK,
        /** 按声明顺序保留未排除字段。 */
        OMIT;

        /** 生成带注解名的诊断。 */
        String message(String detail) {
            return (this == PICK ? "@Pick" : "@Omit") + "： " + detail;
        }
    }

    /**
     * 记录注解项的位置。两个清单都从下标 0 开始，必须同时记录参数名才能找到正确的字面量。
     * @param attribute 参数名
     * @param index 项的下标，为 -1 时指向整个清单
     */
    record Entry(String attribute, int index) {
        /** 在所属参数中找到要圈出的语法树节点。 */
        <P> P position(FieldList<P> fields, FieldList<P> aliases) {
            var list = ALIAS.equals(attribute) ? aliases : fields;
            return index < 0 ? list.expression() : list.entries().get(index);
        }
    }

    /** 自动保留的字段没有自己的字面量，诊断沿用 fields 清单的位置。 */
    static final Entry FIELD_LIST = new Entry(FIELDS, -1);

    /**
     * 一个编译器读出的注解清单，保留字符串和对应位置，供选择规则和诊断分别使用。
     * @param expression 整个参数值的语法树
     * @param entries 各项字面量的语法树
     * @param values 各项解码后的字符串
     */
    record FieldList<P>(P expression, List<P> entries, List<String> values) {}

    /**
     * 一条已解析的别名，后续仍用原名查找来源字段。
     * @param sourceName 来源的有效字段名
     * @param name 要生成的目标字段名
     */
    record Alias(String sourceName, String name) {}

    /**
     * 要保留的字段，原名用来读取来源，最终名用来生成目标，位置用于报告冲突。
     * @param sourceName 来源的有效字段名
     * @param name 目标使用的最终名
     * @param entry 指定此字段的注解位置
     */
    record Field(String sourceName, String name, Entry entry) {
        /** 判断最终名是否由显式别名指定。 */
        boolean aliased() {
            return !sourceName.equals(name);
        }
    }

    /**
     * 首个选择错误。
     * @param message 包含注解名的中文诊断
     * @param entry 错误在注解清单中的位置
     */
    record Failure(String message, Entry entry) {}

    /** 选取的字段或阻止生成的错误。 */
    record Selection(List<Field> fields, Failure failure) {}

    /**
     * 校验选择清单及别名，再按 Pick 的书写顺序或 Omit 的来源顺序返回字段。
     * Omit 用原名排除字段，并为每个保留字段应用已声明的别名。
     */
    static Selection select(Mode mode, List<String> names, List<String> aliases, Map<String, ?> available, String source) {
        if (mode == Mode.PICK && names.isEmpty()) {
            return new Selection(List.of(), failure(mode, "fields 不能为空", FIELD_LIST));
        }
        var listed = new LinkedHashMap<String, Field>();
        var failure = readEntries(mode, FIELDS, names, available, source, Set.of(), listed);
        if (failure != null) return new Selection(List.of(), failure);
        if (mode == Mode.PICK) return new Selection(List.copyOf(listed.values()), null);

        var renamed = new HashMap<String, Field>();
        failure = readEntries(mode, ALIAS, aliases, available, source, listed.keySet(), renamed);
        if (failure != null) return new Selection(List.of(), failure);
        var fields = new ArrayList<Field>();
        for (String name : available.keySet()) {
            if (listed.containsKey(name)) continue;
            fields.add(renamed.getOrDefault(name, new Field(name, name, FIELD_LIST)));
        }
        return new Selection(List.copyOf(fields), null);
    }

    /** 逐项解析一个清单，同一原名只登记一次。Omit 的别名还须避开已排除的字段。 */
    private static Failure readEntries(Mode mode, String attribute, List<String> values, Map<String, ?> available,
                                       String source, Set<String> excluded, Map<String, Field> fields) {
        boolean aliasList = ALIAS.equals(attribute);
        for (int index = 0; index < values.size(); index++) {
            var entry = new Entry(attribute, index);
            String value = values.get(index);
            boolean hasSeparator = value.indexOf(ALIAS_SEPARATOR) >= 0;
            if (mode == Mode.OMIT && !aliasList && hasSeparator) {
                return failure(mode, "fields 只接受要排除的原名，请在 alias 中为保留字段指定别名", entry);
            }

            Alias names;
            try {
                names = aliasList || hasSeparator ? parseAlias(value) : new Alias(value, value);
            } catch (IllegalArgumentException invalid) {
                return failure(mode, invalid.getMessage(), entry);
            }
            String original = names.sourceName();
            if (!available.containsKey(original)) {
                return failure(mode, source + " 中没有实例字段「" + original + "」，可用字段 " + available.keySet(), entry);
            }
            if (excluded.contains(original)) {
                return failure(mode, "alias 不能为 fields 已排除的字段「" + original + "」指定别名", entry);
            }
            if (fields.putIfAbsent(original, new Field(original, names.name(), entry)) != null) {
                return failure(mode, duplicateField(original), entry);
            }
        }
        return null;
    }

    /**
     * 解析一条必须有冒号的别名。分别去掉两侧空白，按 Unicode 码点判断新名，
     * 以便接受由一对 UTF-16 代理字符表示的 Java 标识符。拒绝 Java 会忽略的字符，避免别名看似不同却指向同一个名字。
     */
    static Alias parseAlias(String value) {
        int colon = value.indexOf(ALIAS_SEPARATOR);
        if (colon < 0 || colon != value.lastIndexOf(ALIAS_SEPARATOR)) {
            throw new IllegalArgumentException(ALIAS_FORMAT);
        }
        String original = value.substring(0, colon).strip();
        String name = value.substring(colon + 1).strip();
        if (original.isEmpty() || name.isEmpty()) throw new IllegalArgumentException(ALIAS_FORMAT);
        if (name.codePoints().anyMatch(Character::isIdentifierIgnorable)) {
            // 不回显不可见字符，避免诊断本身包含无法辨认的名字。
            throw new IllegalArgumentException("别名必须是合法的 Java 标识符，不能包含 Java 会忽略的字符");
        }
        int first = name.codePointAt(0);
        if (!Character.isJavaIdentifierStart(first)
                || !name.substring(Character.charCount(first)).codePoints().allMatch(Character::isJavaIdentifierPart)
                || SourceVersion.isKeyword(name)) {
            throw new IllegalArgumentException("别名「" + name + "」必须是合法的 Java 标识符，不能是关键字或保留字");
        }
        if (original.equals(name)) {
            throw new IllegalArgumentException("别名与原名「" + original + "」相同，请去掉冒号部分");
        }
        return new Alias(original, name);
    }

    /** 字段内联写法和多条来源声明共用原名重复的诊断。 */
    private static String duplicateField(String name) {
        return "重复字段「" + name + "」";
    }

    /** 未验证版本生成编译警告，已验证版本没有诊断。 */
    static String lombokVersionWarning(String actualVersion) {
        if (TESTED_LOMBOK_VERSION.equals(actualVersion)) return null;
        return "lombokplus 只在 Lombok " + TESTED_LOMBOK_VERSION + " 验证过，升级后请重跑验证";
    }

    /** 生成带投影注解和冲突注解名称的诊断。 */
    static String incompatibleAnnotation(Mode mode, String annotation) {
        return mode.message("暂不支持与 @" + annotation.substring(annotation.lastIndexOf('.') + 1) + " 同用");
    }

    /** 为选择错误补上注解名，并保留待标注的参数与项下标。 */
    private static Failure failure(Mode mode, String message, Entry entry) {
        return new Failure(mode.message(message), entry);
    }

    /** 按默认 Lombok 规则生成普通类的访问器名，record 使用组件名。 */
    static String accessor(String name, boolean primitiveBoolean, boolean record) {
        if (record) {
            return name;
        }
        if (primitiveBoolean && name.startsWith(IS) && name.length() > IS.length()
                && !Character.isLowerCase(name.charAt(IS.length()))) {
            return name;
        }
        char first = name.charAt(0);
        if (Character.isLowerCase(first)) {
            first = name.length() > 2 && (Character.isUpperCase(name.charAt(1)) || Character.isTitleCase(name.charAt(1)))
                    ? Character.toUpperCase(first) : Character.toTitleCase(first);
        }
        return (primitiveBoolean ? IS : "get") + first + name.substring(1);
    }

    /** 返回避免和额外组件重名的来源参数名。 */
    static String parameterName(int index, Set<String> used) {
        return freshName(SOURCE_PARAMETER + (index + 1), used);
    }

    /** 返回避免和额外组件重名的来源读取变量名。 */
    static String readName(int index, Set<String> used) {
        return freshName(READ_PARAMETER + index, used);
    }

    /** 避免工厂内部的来源参数、临时变量和额外组件使用同一名称。 */
    private static String freshName(String candidate, Set<String> used) {
        while (!used.add(candidate)) candidate += "$";
        return candidate;
    }

    /** 提示调用者从来源或目标声明中只保留一份同名组件。 */
    static String extraConflict(String name) {
        return "额外组件「" + name + "」与来源字段重名，" + EXTRA_CONFLICT;
    }

    /** 对本次目标的来源解析做记忆化，并用全名检测正在访问的类型。 */
    static final class Resolution<T> {
        /** 尚未完成解析的来源路径，从当前 handler 的目标开始。 */
        private final List<String> path = new ArrayList<>();
        /** 已经解析的来源字段，空值表示其声明有错。 */
        private final Map<String, T> resolved = new HashMap<>();

        /** 先检查回边，再复用本次解析已经得到的来源字段。 */
        T resolve(String name, Supplier<T> read) {
            int start = path.indexOf(name);
            if (start >= 0) {
                var cycle = new ArrayList<>(path.subList(start, path.size()));
                cycle.add(name);
                throw new Cycle(cycle);
            }
            if (resolved.containsKey(name)) return resolved.get(name);
            path.add(name);
            try {
                T result = read.get();
                resolved.put(name, result);
                return result;
            } finally {
                path.removeLast();
            }
        }

        /** 判断错误是否应该由当前 handler 回报。 */
        boolean atRoot() {
            return path.size() == 1;
        }

        /** 为本次解析的直接来源提供一条诊断。 */
        String sourceError(String source, Cycle cycle) {
            if (cycle != null && cycle.contains(path.getFirst())) return cycle.getMessage();
            return "来源 " + source + " 的投影声明有错误";
        }
    }

    /** 解析途中发现的投影环，回到当前目标的直接来源后才报告。 */
    static final class Cycle extends RuntimeException {
        /** 环中出现的全名，用于辨别目标是否是环成员。 */
        private final List<String> types;

        /** 以遍历顺序给出闭合环路径。 */
        Cycle(List<String> types) {
            super("投影来源存在循环：" + String.join(" → ", types));
            this.types = List.copyOf(types);
        }

        /** 判断当前目标是否需要展示完整的环。 */
        boolean contains(String name) {
            return types.contains(name);
        }
    }

    /**
     * 一条目标字段声明的诊断位置，遇到重名时可以指向前面声明的别名。
     * @param mode 该声明所属的投影注解种类
     * @param position 编译器用来圈出声明的语法树
     * @param aliased 声明是否含显式别名
     */
    record MemberSite<P>(Mode mode, P position, boolean aliased) {}

    /**
     * 成员校验错误及引起错误的声明。
     * @param detail 编译诊断的具体原因
     * @param site 诊断对应的声明位置与注解种类
     */
    record Conflict<P>(String detail, MemberSite<P> site) {
        /** 使用被圈出的声明对应的注解名生成诊断。 */
        String message() {
            return site.mode().message(detail);
        }
    }

    /**
     * 同一目标内，一个来源类型的一个原始字段只允许被选中一次。
     * @param source 直接来源类型的全名
     * @param name 字段在直接来源上的有效名称
     */
    private record Origin(String source, String name) {}

    /** 保存现有成员与待生成成员，按来源顺序检查重名。 */
    static final class Members<P> {
        /** 目标是 record 时需要应用 Java 对组件名的限制。 */
        private final boolean record;
        /** 目标原有的字段及类型成员名。 */
        private final Set<String> existingFields;
        /** 目标原有的无参方法名。 */
        private final Set<String> existingMethods;
        /** 已选中的来源字段，以来源类型和原名区分。 */
        private final Set<Origin> origins = new HashSet<>();
        /** 最终名对应的声明位置，用于优先标注冲突中的别名字面量。 */
        private final Map<String, MemberSite<P>> selected = new HashMap<>();
        /** 已规划生成的访问器。 */
        private final Set<String> accessors = new HashSet<>();

        /** 记录生成前目标的成员名。 */
        Members(Collection<String> fields, Collection<String> methods, boolean record) {
            existingFields = Set.copyOf(fields);
            existingMethods = Set.copyOf(methods);
            this.record = record;
        }

        /** 按原名检查来源重复，再按最终名检查字段和访问器，只在检查通过后登记。 */
        Conflict<P> add(String source, Field field, String accessor, Mode mode, P position) {
            var origin = new Origin(source, field.sourceName());
            var site = new MemberSite<>(mode, position, field.aliased());
            if (origins.contains(origin)) {
                return new Conflict<>(duplicateField(field.sourceName()), site);
            }
            String name = field.name();
            // 通过 AST 生成组件会跳过源码语法检查，在别名字面量处报告 Java 的组件名限制。
            if (record && field.aliased() && RESERVED_COMPONENT_NAMES.contains(name)) {
                return new Conflict<>("别名「" + name + "」不能用作 record 组件名", site);
            }
            var previous = selected.get(name);
            if (previous != null) {
                // 当前也是别名时圈当前字符串，否则优先圈已经登记的别名。
                var location = previous.aliased() && !site.aliased() ? previous : site;
                return new Conflict<>("来源之间有重名字段「" + name + "」，请重命名或用 fields 只保留其一", location);
            }
            if (existingFields.contains(name) || existingMethods.contains(name) || existingMethods.contains(accessor)) {
                return new Conflict<>("目标已有手写的同名成员「" + name + "」或访问器「" + accessor + "」", site);
            }
            if (!accessors.add(accessor)) {
                return new Conflict<>("多个字段会生成同名访问器「" + accessor + "」", site);
            }
            origins.add(origin);
            selected.put(name, site);
            return null;
        }
    }
}
