package io.github.icodejoo.lombokplus;

import java.io.IOException;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Signature;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;

/** 在 ECJ 尚无绑定时，从可见的 class 文件还原字段、组件顺序和类型签名。 */
final class EcjBinaryProjection {
    /** Java 模型由 jdtls 提供，独立 ECJ 不依赖它。 */
    private static final String JAVA_MODEL = "org.eclipse.jdt.core.";
    /** Eclipse Builder 的编译单元通过资源句柄关联到 Java 工程。 */
    private static final String BUILDER_SOURCE = "org.eclipse.jdt.internal.core.builder.SourceFile";
    /** 编译产物扩展名。 */
    private static final String CLASS_EXTENSION = ".class";

    /** 禁止实例化二进制来源读取工具。 */
    private EcjBinaryProjection() {}

    /** 先查语言服务的工程类路径，再查独立编译器 JVM 可见的类文件。 */
    static CompilationUnitDeclaration read(String name, ICompilationUnit context) throws IOException {
        byte[] bytes = projectBytes(name, context);
        if (bytes == null) bytes = runtimeBytes(name);
        if (bytes == null) return null;
        ClassModel model = ClassFile.of().parse(bytes);
        String file = EcjProjectionSource.simpleName(name) + EcjProjectionSource.JAVA_EXTENSION;
        return EcjProjectionSource.parse(file, declaration(name, model).toCharArray());
    }

    /** 仅在 JDT 托管的编译单元中查询 Java 模型，读取二进制句柄而不加载类。 */
    private static byte[] projectBytes(String name, ICompilationUnit context) {
        if (context == null) return null;
        ClassLoader loader = context.getClass().getClassLoader();
        try {
            var elementApi = Class.forName(JAVA_MODEL + "IJavaElement", false, loader);
            Object element = context;
            if (!elementApi.isInstance(element)) {
                if (!context.getClass().getName().equals(BUILDER_SOURCE)) return null;
                // 编辑器工作副本本身是 Java 元素，后台 Builder 使用 SourceFile 包装 IFile。
                var resource = context.getClass().getField("resource").get(context);
                var resourceApi = Class.forName("org.eclipse.core.resources.IFile", false, loader);
                var javaCore = Class.forName(JAVA_MODEL + "JavaCore", false, loader);
                element = javaCore.getMethod("createCompilationUnitFrom", resourceApi).invoke(null, resource);
                if (element == null) return null;
            }
            var projectApi = Class.forName(JAVA_MODEL + "IJavaProject", false, loader);
            var typeApi = Class.forName(JAVA_MODEL + "IType", false, loader);
            var fileApi = Class.forName(JAVA_MODEL + "IClassFile", false, loader);
            var project = elementApi.getMethod("getJavaProject").invoke(element);
            var type = projectApi.getMethod("findType", String.class).invoke(project, name);
            if (type == null || !(boolean) typeApi.getMethod("isBinary").invoke(type)) return null;
            var file = typeApi.getMethod("getClassFile").invoke(type);
            return (byte[]) fileApi.getMethod("getBytes").invoke(file);
        } catch (ReflectiveOperationException inaccessible) {
            // 独立 ECJ 无 Java 模型，编辑器临时单元也可能还未纳入工程。
            return null;
        }
    }

    /** 在 JVM 类路径搜索目录和 jar，并兼顾成员类的二进制文件名。 */
    private static byte[] runtimeBytes(String name) throws IOException {
        String file = name.replace('.', '/');
        for (;;) {
            try (var input = ClassLoader.getSystemResourceAsStream(file + CLASS_EXTENSION)) {
                if (input != null) return input.readAllBytes();
            }
            int boundary = file.lastIndexOf('/');
            if (boundary < 0) return null;
            file = file.substring(0, boundary) + '$' + file.substring(boundary + 1);
        }
    }

    /** 用 ECJ 已有的 diet parser 读入仅含二进制字段声明的临时 AST。 */
    private static String declaration(String name, ClassModel model) {
        var innerNames = new HashMap<String, String>();
        model.findAttribute(Attributes.innerClasses()).ifPresent(table -> table.classes().forEach(info -> {
            if (info.outerClass().isPresent() && info.innerName().isPresent()) {
                innerNames.put(info.innerClass().asInternalName(),
                        info.outerClass().get().asInternalName() + "." + info.innerName().get().stringValue());
            }
        }));
        var record = model.findAttribute(Attributes.record());
        var fields = new ArrayList<String>();
        if (record.isPresent()) {
            for (var component : record.get().components()) {
                fields.add(member(component.name().stringValue(), component.descriptor().stringValue(), component, innerNames));
            }
        } else {
            for (FieldModel field : model.fields()) {
                if (field.flags().has(AccessFlag.STATIC) || field.flags().has(AccessFlag.SYNTHETIC)) continue;
                fields.add(member(field.fieldName().stringValue(), field.fieldType().stringValue(), field, innerNames));
            }
        }
        StringBuilder text = new StringBuilder();
        int separator = name.lastIndexOf('.');
        if (separator >= 0) text.append("package ").append(name, 0, separator).append("; ");
        text.append(record.isPresent() ? "record " : "class ").append(name.substring(separator + 1));
        model.findAttribute(Attributes.signature()).ifPresent(signature -> {
            var parameters = ClassSignature.parseFrom(signature.signature().stringValue()).typeParameters();
            if (!parameters.isEmpty()) {
                text.append('<').append(String.join(", ", parameters.stream().map(Signature.TypeParam::identifier).toList()))
                        .append('>');
            }
        });
        if (record.isPresent()) {
            text.append('(').append(String.join(", ", fields)).append(')');
        }
        text.append(" {");
        if (record.isEmpty()) for (String field : fields) text.append(field).append(';');
        return text.append('}').toString();
    }

    /** 用泛型签名恢复字段类型，没有泛型签名时直接使用类型描述符。 */
    private static String member(String name, String descriptor, AttributedElement member, Map<String, String> innerNames) {
        var signature = member.findAttribute(Attributes.signature()).map(attribute -> attribute.signature().stringValue());
        return type(Signature.parseFrom(signature.orElse(descriptor)), innerNames) + " " + name;
    }

    /** 将类文件签名还原为 Java 类型语法，交给已有限定类型逻辑。 */
    private static String type(Signature signature, Map<String, String> innerNames) {
        return switch (signature) {
            case Signature.BaseTypeSig base -> ClassDesc.ofDescriptor(String.valueOf(base.baseType())).displayName();
            case Signature.ArrayTypeSig array -> type(array.componentSignature(), innerNames) + "[]";
            case Signature.TypeVarSig parameter -> parameter.identifier();
            case Signature.ClassTypeSig reference -> {
                String name = reference.outerType().map(outer -> type(outer, innerNames) + "." + reference.className())
                        .orElseGet(() -> javaName(reference.className(), innerNames));
                if (reference.typeArgs().isEmpty()) yield name;
                yield name + "<" + String.join(", ", reference.typeArgs().stream()
                        .map(argument -> typeArgument(argument, innerNames)).toList()) + ">";
            }
        };
    }

    /** 保留泛型字段的通配符及上下界。 */
    private static String typeArgument(Signature.TypeArg argument, Map<String, String> innerNames) {
        if (!(argument instanceof Signature.TypeArg.Bounded bounded)) return "?";
        String prefix = switch (bounded.wildcardIndicator()) {
            case NONE -> "";
            case EXTENDS -> "? extends ";
            case SUPER -> "? super ";
        };
        return prefix + type(bounded.boundType(), innerNames);
    }

    /** 依据 InnerClasses 属性匹配真正的成员类，保留合法标识符中的美元符号。 */
    private static String javaName(String binaryName, Map<String, String> innerNames) {
        String nested = innerNames.get(binaryName);
        if (nested == null) return binaryName.replace('/', '.');
        int separator = nested.lastIndexOf('.');
        return javaName(nested.substring(0, separator), innerNames) + nested.substring(separator);
    }
}
