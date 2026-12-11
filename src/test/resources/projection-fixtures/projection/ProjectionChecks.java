package projection;

import java.util.Arrays;
import java.util.List;

/** 同时校验构造器、访问器以及静态工厂在调用端可用。 */
public final class ProjectionChecks {
    /** 禁止实例化。 */
    private ProjectionChecks() {}

    /** 检查用户的真实声明以及第三级投影。 */
    public static void check() throws Exception {
        var user = new User(12L, "leon");
        var first = UserVO.from(user, 2);
        var second = UserVO2.from(first, 18);
        var third = UserVO3.from(second);
        if (!new UserVO(12L, "leon", 2).equals(first) || !new UserVO2(12L, "leon", 2, 18).equals(second)
                || !new UserVO3(12L, 2, 18).equals(third)) throw new AssertionError("工厂或构造器参数");
        Long id = second.id();
        String username = second.username();
        Integer sex = second.sex();
        Integer age = second.age();
        if (id != 12L || !username.equals("leon") || sex != 2 || age != 18) throw new AssertionError("访问器");
        checkComponents(UserVO.class, "id", "username", "sex");
        checkComponents(UserVO2.class, "id", "username", "sex", "age");
        checkComponents(UserVO3.class, "id", "sex", "age");
        if (UserVO.from(null, 2) != null || UserVO2.from(null, 18) != null || UserVO3.from(null) != null
                || UserVO.from(user, null).sex() != null || UserVO2.from(first, null).age() != null)
            throw new AssertionError("只对来源参数判空");
        if (Arrays.stream(UserVO2.class.getDeclaredMethods()).filter(method -> method.getName().equals("from")).count() != 1
                || UserVO2.class.getDeclaredMethod("from", UserVO.class, Integer.class).getReturnType() != UserVO2.class)
            throw new AssertionError("工厂只接受直接来源");
        if (UserVO.class.getDeclaredField("username").isAnnotationPresent(Deprecated.class))
            throw new AssertionError("生成组件继承了来源注解");
    }

    /** 比较 record 的运行时组件顺序。 */
    private static void checkComponents(Class<?> type, String... expected) {
        var actual = Arrays.stream(type.getRecordComponents()).map(component -> component.getName()).toList();
        if (!actual.equals(List.of(expected))) throw new AssertionError(actual);
    }
}
