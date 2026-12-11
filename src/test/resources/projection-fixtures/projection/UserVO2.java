package projection;

import io.github.icodejoo.lombokplus.Pick;

/** 在上一层账号资料上追加年龄。 */
@Pick(from = UserVO.class, fields = {"id", "username", "sex"})
public record UserVO2(Integer age) {}
