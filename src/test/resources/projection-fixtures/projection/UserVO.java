package projection;

import io.github.icodejoo.lombokplus.Pick;

/** 带性别组件的账号资料。 */
@Pick(from = User.class, fields = {"id", "username"})
public record UserVO(Integer sex) {}
