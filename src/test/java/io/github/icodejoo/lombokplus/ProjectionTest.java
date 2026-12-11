package io.github.icodejoo.lombokplus;

import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static io.github.icodejoo.lombokplus.Projection.*;
import static org.junit.jupiter.api.Assertions.*;

/** 校验编译器无关的选择与成员命名规则。 */
class ProjectionTest {
    /** 普通可选字段。 */
    private static final String ID = "id";
    /** 第二个普通字段。 */
    private static final String NAME = "name";
    /** 来源类型名。 */
    private static final String SOURCE = "model.User";
    /** 用于验证别名是否进入选择结果的新名。 */
    private static final String USER_ID = "userId";
    /** id 的别名声明前半部分，测试可替换不同新名。 */
    private static final String ID_ALIAS_PREFIX = ID + ':';
    /** 把 id 改名为 userId 的完整声明。 */
    private static final String ID_ALIAS = ID_ALIAS_PREFIX + USER_ID;
    /** 用于验证 Omit 排除清单的字段。 */
    private static final String PASSWORD = "password";

    /** 白名单保留用户顺序，黑名单按声明顺序保留。 */
    @Test
    void preservesSelectionOrder() {
        var fields = new LinkedHashMap<String, Integer>();
        fields.put(ID, 1);
        fields.put(NAME, 2);
        fields.put(PASSWORD, 3);
        assertEquals(List.of(new Field(NAME, NAME, new Entry(FIELDS, 0)), new Field(ID, ID, new Entry(FIELDS, 1))),
                select(Mode.PICK, List.of(NAME, ID), List.of(), fields, SOURCE).fields());
        assertEquals(List.of(new Field(ID, ID, FIELD_LIST), new Field(NAME, NAME, FIELD_LIST)),
                select(Mode.OMIT, List.of(PASSWORD), List.of(), fields, SOURCE).fields());
    }

    /** 两侧各自去掉半角或全角空白，保留原名大小写和可用的 Unicode 字符。 */
    @Test
    void parsesAliases() {
        assertEquals(new Alias(ID, USER_ID), parseAlias(ID_ALIAS));
        assertEquals(new Alias(ID, USER_ID), parseAlias(" %s : %s ".formatted(ID, USER_ID)));
        assertEquals(new Alias("ID", USER_ID), parseAlias(" ID\t : \t" + USER_ID + " "));
        assertEquals(new Alias(ID, USER_ID), parseAlias("\u3000%s\u3000:\u3000%s\u3000".formatted(ID, USER_ID)));
        String unicodeName = "\uD801\uDC00名2";
        assertEquals(new Alias(ID, unicodeName), parseAlias(ID_ALIAS_PREFIX + unicodeName));
    }

    /** Java 忽略的零宽字符会使别名无效，诊断也不应回显该字符。 */
    @Test
    void rejectsIgnorableIdentifierCharacters() {
        String zeroWidthSpace = "\u200B";
        var error = assertThrows(IllegalArgumentException.class,
                () -> parseAlias(ID_ALIAS + zeroWidthSpace));
        assertTrue(error.getMessage().contains("必须是合法的 Java 标识符"), error.getMessage());
        assertFalse(error.getMessage().contains(zeroWidthSpace), error.getMessage());
    }

    /** 每条无效别名都抛出对应的错误，涵盖空白、冒号个数、名称和 Java 保留字。 */
    @ParameterizedTest
    @CsvSource(value = {
            "''|原名:新名", "id|原名:新名", "id:a:b|原名:新名", "id::a|原名:新名",
            "' :name'|原名:新名", "'id:  '|原名:新名", "id:class|合法的 Java 标识符",
            "id:true|合法的 Java 标识符", "id:false|合法的 Java 标识符", "id:null|合法的 Java 标识符",
            "id:_|合法的 Java 标识符", "id:9name|合法的 Java 标识符", "id:a-b|合法的 Java 标识符",
            "id:id|请去掉冒号部分"
    }, delimiter = '|')
    void rejectsInvalidAliases(String value, String expected) {
        var error = assertThrows(IllegalArgumentException.class, () -> parseAlias(value));
        assertTrue(error.getMessage().contains(expected), error.getMessage());
    }

    /** Pick 按书写顺序选取，Omit 按来源顺序保留，二者都保留字面量所属的位置。 */
    @Test
    void selectsAliasesWithoutReorderingOmitFields() {
        var fields = new LinkedHashMap<String, Integer>();
        fields.put(ID, 1);
        fields.put(NAME, 2);
        fields.put(PASSWORD, 3);
        assertEquals(List.of(new Field(NAME, NAME, new Entry(FIELDS, 0)), new Field(ID, USER_ID, new Entry(FIELDS, 1))),
                select(Mode.PICK, List.of(NAME, ID_ALIAS), List.of(), fields, SOURCE).fields());
        assertEquals(List.of(new Field(ID, USER_ID, new Entry(ALIAS, 1)), new Field(NAME, "label", new Entry(ALIAS, 0))),
                select(Mode.OMIT, List.of(PASSWORD), List.of("name:label", ID_ALIAS), fields, SOURCE).fields());
    }

    /** 生成符合 Lombok 默认约定的类访问器以及 record 访问器。 */
    @Test
    void namesAccessorsByKindAndType() {
        assertEquals("isActive", accessor("active", true, false));
        assertEquals("isActive", accessor("isActive", true, false));
        assertEquals("getActive", accessor("active", false, false));
        assertEquals("getURL", accessor("uRL", false, false));
        assertEquals(NAME, accessor(NAME, false, true));
    }

    /** 检查已有成员和不同来源间的字段或访问器名称冲突。 */
    @Test
    void rejectsMemberAndAccessorCollisions() {
        String active = "active";
        String isActive = "isActive";
        String getName = "getName";
        var members = new Members<String>(List.of(ID), List.of(getName), false);
        assertTrue(members.add(SOURCE, new Field(ID, ID, FIELD_LIST), "getId", Mode.PICK, FIELDS).message().contains("手写"));
        assertTrue(members.add(SOURCE, new Field(NAME, NAME, FIELD_LIST), getName, Mode.PICK, FIELDS).message().contains("手写"));
        var activeField = new Field(active, active, FIELD_LIST);
        assertNull(members.add(SOURCE, activeField, isActive, Mode.PICK, FIELDS));
        assertTrue(members.add(SOURCE, new Field(isActive, isActive, FIELD_LIST), isActive, Mode.PICK, FIELDS)
                .message().contains("同名访问器"));
        assertTrue(members.add("model.Other", activeField, "another", Mode.PICK, FIELDS).message().contains("重名字段"));
    }

    /** 前一条声明用了别名时，后来的原名冲突要标在前一条别名上。 */
    @Test
    void locatesFinalNameCollisionOnAlias() {
        var members = new Members<String>(List.of(), List.of(), true);
        assertNull(members.add(SOURCE, new Field(ID, USER_ID, new Entry(FIELDS, 0)), USER_ID, Mode.PICK, ID_ALIAS));
        var conflict = members.add("model.Other", new Field(USER_ID, USER_ID, FIELD_LIST), USER_ID, Mode.OMIT, FIELDS);
        assertEquals(new MemberSite<>(Mode.PICK, ID_ALIAS, true), conflict.site());
        assertTrue(conflict.message().contains("重名字段「" + USER_ID + "」"), conflict.message());
    }
}
