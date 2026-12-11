package io.github.icodejoo.lombokplus.gradle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 定位一个 TOML 设置项并替换其中的参数，保留其余文本。 */
final class OpenIdeaSettings {
    /** OpenIDEA 的项目级 Java 设置表的两个键段。 */
    private static final List<String> JAVA_PATH = List.of("languages", "java");
    /** 唯一允许插入或编辑的表头。 */
    private static final String JAVA_HEADER = "[" + String.join(".", JAVA_PATH) + "]";
    /** 默认参数必须与 OpenIDEA 一致，因为配置值会替换它的默认值。 */
    static final String DEFAULT_ARGUMENTS = "-XX:+UseG1GC -XX:G1PeriodicGCInterval=60000 "
            + "-XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 -Xmx2G -Xms100m";
    /** 编辑器读取 JVM 参数的键名。 */
    static final String ARGUMENT_KEY = "jdtlsVmArgs";
    /** 代理 JVM 参数的前缀。 */
    static final String AGENT_ARGUMENT = "-javaagent:";
    /** 源码根 JVM 属性的前缀。 */
    static final String ROOTS_ARGUMENT = "-Dlombokplus.sourceRoots=";
    /** 识别单行基本字符串时，反斜杠和其后字符作为一组。 */
    private static final String BASIC_STRING = "\"(?:[^\"\\\\]|\\\\.)*\"";
    /** TOML 一段键名可以是裸键、基本字符串或字面量字符串。 */
    private static final String KEY_PART = "(?:[A-Za-z0-9_-]+|" + BASIC_STRING + "|'[^']*')";
    /** 点分键的各段可以带引号，点两侧可以有空格或制表符。 */
    private static final String KEY_PATH = KEY_PART + "(?:[ \t]*\\.[ \t]*" + KEY_PART + ")*";
    /** 读到单个键段后再解码，用于检测其他写法是否与目标键冲突。 */
    private static final Pattern KEY = Pattern.compile(KEY_PART);
    /** 匹配普通表头和数组表头，保留括号和内部键供精确比较。 */
    private static final Pattern HEADER = Pattern.compile("[ \t]*(\\[{1,2})[ \t]*(" + KEY_PATH
            + ")[ \t]*(\\]{1,2})[ \t]*(?:#.*)?");
    /** 匹配一行赋值到值起点，值和行尾注释由后续逻辑处理。 */
    private static final Pattern ASSIGNMENT = Pattern.compile("[ \t]*(" + KEY_PATH + ")[ \t]*=[ \t]*");
    /** 目标键仅支持一个基本字符串，末尾可以有空白与注释。 */
    private static final Pattern ARGUMENT_VALUE = Pattern.compile("(" + BASIC_STRING + ")[ \t]*(?:#.*)?");
    /** 参数以空白为分隔符，使用匹配区间保留用户参数间的原有空白。 */
    private static final Pattern PARAMETER = Pattern.compile("\\S+", Pattern.UNICODE_CHARACTER_CLASS);
    /** 转义字符也是 TOML 基本字符串中转义序列的起点。 */
    private static final char BACKSLASH = '\\';
    /** 基本字符串用双引号。 */
    private static final char DOUBLE_QUOTE = '"';
    /** 字面量字符串用单引号。 */
    private static final char SINGLE_QUOTE = '\'';
    /** TOML 行尾注释起点。 */
    private static final char COMMENT = '#';
    /** 多行基本字符串的分隔符。 */
    private static final String MULTILINE_BASIC = "\"\"\"";
    /** 多行字面量字符串的分隔符。 */
    private static final String MULTILINE_LITERAL = "'''";
    /** 优先沿用 Windows 文件的行尾。 */
    private static final String CRLF = "\r\n";
    /** 新文件和 Unix 文件使用 LF。 */
    private static final String LF = "\n";
    /** 自动编辑拒绝带 UTF-8 BOM 的文件。 */
    private static final char BOM = '\uFEFF';

    /** 仅提供文本编辑方法。 */
    private OpenIdeaSettings() {}

    /** 返回更新后的文件内容，遇到不能确定的写法时以中文原因拒绝编辑。 */
    static String edit(String original, String agentArgument, String rootsArgument) {
        String args = agentArgument + " " + rootsArgument;
        String newEntry = ARGUMENT_KEY + " = " + encode(DEFAULT_ARGUMENTS + " " + args);
        if (original == null) {
            return JAVA_HEADER + LF + newEntry + LF;
        }
        if (!original.isEmpty() && original.charAt(0) == BOM) {
            throw new IllegalArgumentException("文件带有 UTF-8 BOM");
        }
        String newline = original.contains(CRLF) ? CRLF : LF;
        String withoutCrLf = original.replace(CRLF, "");
        if (withoutCrLf.indexOf('\r') >= 0 || (newline.equals(CRLF) && withoutCrLf.contains(LF))) {
            throw new IllegalArgumentException("文件混用了行尾格式");
        }

        var lines = new ArrayList<>(original.lines().toList());
        var value = new OtherValue();
        List<String> table = List.of();
        boolean inJava = false;
        int insertion = -1;
        int argumentLine = -1;
        String updatedLine = null;
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if (value.isContinued()) {
                value.scan(line, 0);
                if (inJava && !value.isContinued()) {
                    insertion = index + 1;
                }
                continue;
            }
            String trimmed = line.stripLeading();
            if (trimmed.isEmpty() || trimmed.charAt(0) == COMMENT) {
                continue;
            }
            var header = HEADER.matcher(line);
            if (header.matches() && header.group(1).length() == header.group(3).length()) {
                table = keyParts(header.group(2));
                boolean array = header.group(1).length() == 2;
                inJava = table.equals(JAVA_PATH);
                if (table.contains(ARGUMENT_KEY) || (array && startsWith(JAVA_PATH, table))) {
                    throw unsupported(index, "表头与目标设置冲突");
                }
                if (inJava) {
                    if (insertion != -1 || !JAVA_HEADER.equals(line.substring(header.start(1), header.end(3)))) {
                        throw unsupported(index, "Java 表头重复或使用了特殊写法");
                    }
                    insertion = index + 1;
                }
                continue;
            }

            var assignment = ASSIGNMENT.matcher(line);
            if (!assignment.lookingAt() || assignment.end() == line.length()
                    || line.charAt(assignment.end()) == COMMENT) {
                throw unsupported(index, "无法识别 TOML 表头或键值");
            }
            String key = assignment.group(1);
            var parts = keyParts(key);
            if (parts.contains(ARGUMENT_KEY)) {
                if (!inJava || !ARGUMENT_KEY.equals(key) || argumentLine != -1) {
                    throw unsupported(index, "JVM 参数键重复、位于其他表中，或使用了特殊写法");
                }
                updatedLine = updateArgument(line, assignment.end(), agentArgument, args, index);
                argumentLine = index;
            } else {
                if (table.size() < JAVA_PATH.size()) {
                    var fullKey = new ArrayList<>(table);
                    fullKey.addAll(parts);
                    if (startsWith(JAVA_PATH, fullKey) || startsWith(fullKey, JAVA_PATH)) {
                        throw unsupported(index, "Java 表由点分键或内联表定义");
                    }
                }
                value.scan(line, assignment.end());
            }
            if (inJava) {
                insertion = index + 1;
            }
        }
        if (value.isContinued()) {
            throw unsupported(lines.size() - 1, "文件末尾还有未闭合的字符串、数组或内联表");
        }
        if (argumentLine != -1) {
            if (lines.get(argumentLine).equals(updatedLine)) {
                return original;
            }
            lines.set(argumentLine, updatedLine);
        } else if (insertion != -1) {
            lines.add(insertion, newEntry);
        } else {
            if (!lines.isEmpty() && !lines.get(lines.size() - 1).isBlank()) {
                lines.add("");
            }
            lines.add(JAVA_HEADER);
            lines.add(newEntry);
        }
        return String.join(newline, lines) + (original.endsWith(LF) ? newline : "");
    }

    /** 精确替换引号中的值，保留缩进、等号两边的格式和行尾注释。 */
    private static String updateArgument(String line, int start, String agentArgument, String args, int index) {
        var field = ARGUMENT_VALUE.matcher(line).region(start, line.length());
        if (!field.matches()) {
            throw unsupported(index, "JVM 参数必须是单行双引号基本字符串");
        }
        String before = decode(field.group(1));
        var parameters = PARAMETER.matcher(before);
        var updated = new StringBuilder();
        int previousEnd = 0;
        while (parameters.find()) {
            String parameter = parameters.group();
            // 自定义代理文件名没有固定后缀，重复执行时仍须去掉当前路径再追加。
            boolean oldAgent = parameter.equals(agentArgument) || isDefaultAgent(parameter);
            if (!oldAgent && !parameter.startsWith(ROOTS_ARGUMENT)) {
                if (!updated.isEmpty()) {
                    updated.append(before, previousEnd, parameters.start());
                }
                updated.append(parameter);
            }
            previousEnd = parameters.end();
        }
        if (!updated.isEmpty()) {
            updated.append(' ');
        }
        String after = updated.append(args).toString();
        return before.equals(after) ? line : line.substring(0, start) + encode(after) + line.substring(field.end(1));
    }

    /** 只以完整的默认文件名识别旧代理，兼容两种路径分隔符。 */
    private static boolean isDefaultAgent(String parameter) {
        if (!parameter.startsWith(AGENT_ARGUMENT)) {
            return false;
        }
        int separator = Math.max(parameter.lastIndexOf('/'), parameter.lastIndexOf(BACKSLASH));
        int start = Math.max(AGENT_ARGUMENT.length(), separator + 1);
        return parameter.substring(start).equals(LombokPlusPlugin.AGENT_FILENAME);
    }

    /** 拆开已识别的键路径，并解码带引号的键段。 */
    private static List<String> keyParts(String path) {
        var matcher = KEY.matcher(path);
        var parts = new ArrayList<String>();
        while (matcher.find()) {
            String part = matcher.group();
            parts.add(switch (part.charAt(0)) {
                case DOUBLE_QUOTE -> decode(part);
                case SINGLE_QUOTE -> part.substring(1, part.length() - 1);
                default -> part;
            });
        }
        return parts;
    }

    /** 判断一串键段是否是另一串的开头，避免把包含点的引号键当作点分键。 */
    private static boolean startsWith(List<String> path, List<String> prefix) {
        return path.size() >= prefix.size() && path.subList(0, prefix.size()).equals(prefix);
    }

    /** 将 TOML 基本字符串解码为 JVM 实际收到的内容。 */
    private static String decode(String quoted) {
        var decoded = new StringBuilder();
        int end = quoted.length() - 1;
        for (int index = 1; index < end; index++) {
            char character = quoted.charAt(index);
            if (character != BACKSLASH) {
                if ((character < ' ' && character != '\t') || character == 0x7f) {
                    throw new IllegalArgumentException("基本字符串含有未转义的控制字符");
                }
                decoded.append(character);
                continue;
            }
            char escape = quoted.charAt(++index);
            switch (escape) {
                case BACKSLASH, DOUBLE_QUOTE -> decoded.append(escape);
                case 'b' -> decoded.append('\b');
                case 't' -> decoded.append('\t');
                case 'n' -> decoded.append('\n');
                case 'f' -> decoded.append('\f');
                case 'r' -> decoded.append('\r');
                case 'u', 'U' -> {
                    int width = escape == 'u' ? 4 : 8;
                    decoded.appendCodePoint(readCodePoint(quoted, index + 1, width));
                    index += width;
                }
                default -> throw new IllegalArgumentException("基本字符串含有无法识别的转义");
            }
        }
        return decoded.toString();
    }

    /** 读取固定长度的十六进制码点，并拒绝无效的 Unicode 标量值。 */
    private static int readCodePoint(String quoted, int start, int width) {
        String failure = "基本字符串含有无效的 Unicode 转义";
        int end = start + width;
        if (end >= quoted.length()) {
            throw new IllegalArgumentException(failure);
        }
        int codePoint = 0;
        for (int index = start; index < end; index++) {
            char character = quoted.charAt(index);
            int digit = character < 128 ? Character.digit(character, 16) : -1;
            if (digit < 0) {
                throw new IllegalArgumentException(failure);
            }
            codePoint = codePoint * 16 + digit;
            if (codePoint > Character.MAX_CODE_POINT) {
                throw new IllegalArgumentException(failure);
            }
        }
        if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
            throw new IllegalArgumentException(failure);
        }
        return codePoint;
    }

    /** 将参数编码为一个单行 TOML 基本字符串。 */
    private static String encode(String text) {
        var result = new StringBuilder().append(DOUBLE_QUOTE);
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == BACKSLASH || character == DOUBLE_QUOTE) {
                result.append(BACKSLASH).append(character);
            } else if (character < ' ' || character == 0x7f) {
                result.append(String.format("\\u%04X", (int) character));
            } else {
                result.append(character);
            }
        }
        return result.append(DOUBLE_QUOTE).toString();
    }

    /** 给警告附上行号，方便用户找到要检查的写法。 */
    private static IllegalArgumentException unsupported(int index, String reason) {
        return new IllegalArgumentException("第 " + (index + 1) + " 行：" + reason);
    }

    /** 跟踪无关键的跨行值，防止把值内部的文字误当作表头或赋值。 */
    private static final class OtherValue {
        /** 由内到外等待闭合的数组或内联表。 */
        private final ArrayDeque<Character> closing = new ArrayDeque<>();
        /** 当前未闭合的多行字符串分隔符。 */
        private String multiline;

        /** 创建没有待跟踪值的扫描状态。 */
        private OtherValue() {}

        /** 判断下一行是否仍属于上一条赋值。 */
        private boolean isContinued() {
            return multiline != null || !closing.isEmpty();
        }

        /** 跳过字符串及注释，只跟踪影响下一行解释的结构。 */
        private void scan(String line, int start) {
            for (int index = start; index < line.length(); index++) {
                char character = line.charAt(index);
                if (multiline != null) {
                    if (line.startsWith(multiline, index)) {
                        char quote = multiline.charAt(0);
                        index += multiline.length() - 1;
                        // 多行字符串的结束引号前还可包含一到两个同类引号。
                        for (int extra = 0; extra < 2 && index + 1 < line.length()
                                && line.charAt(index + 1) == quote; extra++) {
                            index++;
                        }
                        multiline = null;
                    } else if (character == BACKSLASH && multiline.equals(MULTILINE_BASIC)) {
                        index++;
                    }
                } else if (character == COMMENT) {
                    return;
                } else if (line.startsWith(MULTILINE_BASIC, index) || line.startsWith(MULTILINE_LITERAL, index)) {
                    multiline = character == DOUBLE_QUOTE ? MULTILINE_BASIC : MULTILINE_LITERAL;
                    index += multiline.length() - 1;
                } else if (character == DOUBLE_QUOTE || character == SINGLE_QUOTE) {
                    index = singleLineEnd(line, index, character);
                } else if (character == '[' || character == '{') {
                    closing.push(character == '[' ? ']' : '}');
                } else if ((character == ']' || character == '}')
                        && (closing.isEmpty() || closing.pop() != character)) {
                    throw new IllegalArgumentException("数组或内联表的括号不匹配");
                }
            }
        }

        /** 找出无关键值中一个单行字符串的结束引号。 */
        private static int singleLineEnd(String line, int start, char quote) {
            for (int index = start + 1; index < line.length(); index++) {
                char character = line.charAt(index);
                if (character == quote) {
                    return index;
                }
                if (character == BACKSLASH && quote == DOUBLE_QUOTE) {
                    index++;
                }
            }
            throw new IllegalArgumentException("文件中有未闭合的单行字符串");
        }
    }
}
