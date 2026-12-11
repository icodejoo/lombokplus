package projection;

import io.github.icodejoo.lombokplus.Pick;

/**
 * 订单来源，用不同于用户编号的值验证工厂的取值方向。
 * @param id 订单编号
 * @param amount 订单金额
 */
record AliasOrder(long id, int amount) {}

/** 两个来源都有 id，用户编号以 userId 写入 record。 */
@Pick(from = AliasOrder.class, fields = {"id", "amount"})
@Pick(from = User.class, fields = {" id : userId ", "username"})
public record AliasOrderVO() {}
