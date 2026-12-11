package io.github.icodejoo.lombokplus;

import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.util.RecursionGuard;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.augment.PsiAugmentProvider;
import com.intellij.psi.impl.light.LightFieldBuilder;
import com.intellij.psi.impl.light.LightMethodBuilder;
import com.intellij.psi.impl.light.LightTypeParameterBuilder;
import com.intellij.psi.impl.source.PsiExtensibleClass;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.MethodSignature;
import com.intellij.psi.util.MethodSignatureUtil;
import com.intellij.psi.util.PsiModificationTracker;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 把 lombokplus 生成的字段、访问器、构造器和工厂加入 Java 代码洞察。 */
public final class ProjectionAugmentProvider extends PsiAugmentProvider {
    /** IDEA 可用此来源说明标注合成成员。 */
    private static final String ORIGIN = "lombokplus";
    /** 防止类型解析重入本插件的同一个目标，不与其他 PSI 提供器共用递归键。 */
    private static final RecursionGuard<PsiClass> AUGMENTATION = RecursionManager.createGuard("lombokplus.augmentation");

    /** 生成的字段和方法共用一次计算，查找时不重复构建轻量成员。 */
    private record Augments(List<PsiField> fields, List<PsiMethod> methods) {
        /** 没有投影、投影无法解析或索引未就绪时返回空成员。 */
        private static final Augments EMPTY = new Augments(List.of(), List.of());
    }

    /** 创建由插件描述符注册的提供器。 */
    public ProjectionAugmentProvider() {}

    /** 返回指定类型与名称的轻量成员，索引未就绪时返回空列表。 */
    @Override
    protected <T extends PsiElement> @NotNull List<T> getAugments(@NotNull PsiElement element,
                                                                 @NotNull Class<T> type, @Nullable String nameHint) {
        if ((type != PsiField.class && type != PsiMethod.class)
                || !(element instanceof PsiExtensibleClass target) || target instanceof PsiCompiledElement
                || target.getQualifiedName() == null || target.isInterface() || target.isEnum()
                || DumbService.isDumb(target.getProject())) return List.of();

        // 类型解析可能间接重新查询当前类。递归期间返回空，并让平台避免缓存该次不完整结果。
        var augments = AUGMENTATION.doPreventingRecursion(target, false, () -> CachedValuesManager.getCachedValue(target,
                () -> CachedValueProvider.Result.create(generate(target), PsiModificationTracker.MODIFICATION_COUNT)));
        if (augments == null) return List.of();
        if (type == PsiField.class) {
            return augments.fields().stream().filter(field -> nameHint == null || nameHint.equals(field.getName()))
                    .map(type::cast).toList();
        }
        return augments.methods().stream().filter(method -> nameHint == null || nameHint.equals(method.getName()))
                .map(type::cast).toList();
    }

    /** 先登记手写签名，再创建只存在于编辑器中的成员。 */
    private static Augments generate(PsiExtensibleClass target) {
        var plan = ProjectionModel.resolve(target);
        if (plan == null) return Augments.EMPTY;
        var fields = new ArrayList<PsiField>();
        var methods = new ArrayList<PsiMethod>();
        var fieldNames = new HashSet<String>();
        for (var field : target.getOwnFields()) fieldNames.add(field.getName());
        var signatures = MethodSignatureUtil.createErasedMethodSignatureSet();
        for (var method : target.getOwnMethods()) signatures.add(method.getSignature(PsiSubstitutor.EMPTY));
        var constructor = new GeneratedMethod(target, target.getName(), plan.sources().getFirst().annotation());
        constructor.setConstructor(true);
        for (var field : plan.fields()) {
            var parameter = field.parameter();
            if (fieldNames.add(parameter.name())) fields.add(new GeneratedField(target, field));
            String getter = Projection.accessor(parameter.name(), PsiTypes.booleanType().equals(parameter.type()), target.isRecord());
            var method = new GeneratedMethod(target, getter, field.annotation());
            method.setMethodReturnType(parameter.type());
            addMethod(methods, signatures, method);
            constructor.addParameter(parameter.name(), parameter.type());
        }
        // IDEA 已为只含手写组件的 record 提供了原规范构造器，只有新增组件时才补完整签名。
        if (!target.isRecord() || !plan.fields().isEmpty()) {
            for (var extra : plan.extras()) constructor.addParameter(extra.name(), extra.type());
            addMethod(methods, signatures, constructor);
        }
        addMethod(methods, signatures, factory(target, plan));
        return new Augments(List.copyOf(fields), List.copyOf(methods));
    }

    /** 比较擦除后的 Java 签名，防止与手写成员或已生成的成员重复。 */
    private static void addMethod(List<PsiMethod> methods, Set<MethodSignature> signatures, PsiMethod method) {
        if (signatures.add(method.getSignature(PsiSubstitutor.EMPTY))) methods.add(method);
    }

    /** 按注解顺序添加来源参数，最后追加目标原有的 record 组件。 */
    private static PsiMethod factory(PsiClass target, ProjectionModel.Plan plan) {
        var method = new GeneratedMethod(target, Projection.FROM, plan.sources().getFirst().annotation());
        method.addModifier(PsiModifier.STATIC);
        var factory = JavaPsiFacade.getElementFactory(target.getProject());
        var substitutor = target.isRecord() ? copyTypeParameters(target, method, factory) : PsiSubstitutor.EMPTY;
        var returnType = factory.createType(target, substitutor);
        method.setMethodReturnType(target.isRecord() ? returnType : returnType.rawType());
        var usedNames = new HashSet<String>();
        for (var extra : plan.extras()) usedNames.add(extra.name());
        int index = 0;
        for (var source : plan.sources()) method.addParameter(Projection.parameterName(index++, usedNames), source.type());
        for (var extra : plan.extras()) {
            method.addParameter(extra.name(), substitutor.substitute(ProjectionModel.arrayType(extra.type())));
        }
        return method;
    }

    /** 泛型 record 的静态工厂声明自己的类型参数，并将原有的约束绑定到它们。 */
    private static PsiSubstitutor copyTypeParameters(PsiClass target, GeneratedMethod method, PsiElementFactory factory) {
        var originals = target.getTypeParameters();
        var copies = new ArrayList<LightTypeParameterBuilder>();
        PsiSubstitutor substitutor = PsiSubstitutor.EMPTY;
        for (int index = 0; index < originals.length; index++) {
            var original = originals[index];
            var copy = new LightTypeParameterBuilder(original.getName(), method, index);
            copies.add(copy);
            method.addTypeParameter(copy);
            substitutor = substitutor.put(original, factory.createType(copy));
        }
        for (int index = 0; index < originals.length; index++) {
            for (var bound : originals[index].getExtendsListTypes()) {
                copies.get(index).getExtendsList().addReference((PsiClassType) substitutor.substitute(bound));
            }
        }
        return substitutor;
    }

    /** 带来源注解导航的合成方法。 */
    private static final class GeneratedMethod extends LightMethodBuilder implements SyntheticElement {
        /** 创建公开轻量方法，调用者补充签名。 */
        private GeneratedMethod(PsiClass target, String name, PsiAnnotation annotation) {
            super(target.getManager(), JavaLanguage.INSTANCE, name);
            setContainingClass(target);
            setNavigationElement(annotation);
            setOriginInfo(ORIGIN);
            addModifier(PsiModifier.PUBLIC);
        }
    }

    /** 带来源注解导航的合成字段。 */
    private static final class GeneratedField extends LightFieldBuilder implements SyntheticElement {
        /** 创建带原始 PSI 类型的私有不可变字段。 */
        private GeneratedField(PsiClass target, ProjectionModel.Field field) {
            super(target.getManager(), field.parameter().name(), field.parameter().type());
            setContainingClass(target);
            setNavigationElement(field.annotation());
            setOriginInfo(ORIGIN);
            setModifiers(PsiModifier.PRIVATE, PsiModifier.FINAL);
        }
    }
}
