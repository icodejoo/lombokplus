package projection;

import io.github.icodejoo.lombokplus.Omit;

/** 按上一层的最终名保留字段，给两个字段改名，同时验证普通类成员生成。 */
@Omit(from = AliasOrderVO.class, fields = "id", alias = {"username:passwordLabel", "userId:uid"})
public class AliasUserVO {}
