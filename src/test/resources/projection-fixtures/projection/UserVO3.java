package projection;

import io.github.icodejoo.lombokplus.Omit;

/** 复用两级投影的字段和顺序。 */
@Omit(from = UserVO2.class, fields = {"username"})
public record UserVO3() {}
