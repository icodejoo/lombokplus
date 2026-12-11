package projection;

import io.github.icodejoo.lombokplus.Pick;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;

/** 从已改名的 class 字段继续投影，工厂需要调用该 class 上以别名生成的 getter。 */
@Pick(from = AliasUserVO.class, fields = {"uid:accountId", "amount", "passwordLabel:displayName"})
record AliasResult() {}

/** 从已改名的 record 组件继续投影，工厂需要调用 userId()。 */
@Pick(from = AliasOrderVO.class, fields = "userId:buyerId")
record AliasBuyer() {}

/** 在同批源码和独立编译的 class 文件两条路径上检查别名结果。 */
public final class AliasChecks {
    /** 禁止实例化。 */
    private AliasChecks() {}

    /** 检查成员、构造器、getter 和各级工厂的实际结果。 */
    public static void check() {
        var order = new AliasOrder(41, 90);
        var user = new User(12L, "leon");
        var combined = AliasOrderVO.from(order, user);
        if (combined.id() != 41 || combined.amount() != 90 || combined.userId() != 12
                || !combined.username().equals("leon") || !combined.equals(new AliasOrderVO(41, 90, 12L, "leon"))) {
            throw new AssertionError("订单与用户编号或构造器顺序错误");
        }
        var components = Arrays.stream(AliasOrderVO.class.getRecordComponents())
                .map(component -> component.getName()).toList();
        if (!components.equals(List.of("id", "amount", "userId", "username"))) {
            throw new AssertionError(components);
        }

        var userView = AliasUserVO.from(combined);
        var fields = Arrays.stream(AliasUserVO.class.getDeclaredFields()).map(Field::getName).toList();
        if (!fields.equals(List.of("amount", "uid", "passwordLabel")) || userView.getAmount() != 90
                || userView.getUid() != 12 || !userView.getPasswordLabel().equals("leon")) {
            throw new AssertionError("Omit 字段顺序或类工厂错误 " + fields);
        }
        var manual = new AliasUserVO(3, 5L, "manual");
        if (manual.getAmount() != 3 || manual.getUid() != 5 || !manual.getPasswordLabel().equals("manual")) {
            throw new AssertionError("Omit 类构造器顺序错误");
        }
        if (!new AliasResult(12L, 90, "leon").equals(AliasResult.from(userView))
                || !new AliasBuyer(12L).equals(AliasBuyer.from(combined))) {
            throw new AssertionError("下一级未按来源最终名取值");
        }
        if (AliasOrderVO.from(null, user) != null || AliasOrderVO.from(order, null) != null
                || AliasUserVO.from(null) != null || AliasResult.from(null) != null || AliasBuyer.from(null) != null) {
            throw new AssertionError("别名投影的工厂未保持来源判空");
        }
    }
}
