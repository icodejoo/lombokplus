package io.github.icodejoo.lombokplus.gradle;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** 检查 Git 索引中的完整路径，对无法解释的格式拒绝自动编辑。 */
final class GitIndex {
    /** 常规 SHA-1 索引的固定头部和尾部长度。 */
    private static final int HEADER_SIZE = 12;
    /** v2 和 v3 条目在路径前的固定部分（含普通 flags）。 */
    private static final int ENTRY_HEADER_SIZE = 62;
    /** Git SHA-1 对象名与索引校验和的长度。 */
    private static final int HASH_SIZE = 20;
    /** 路径长度占 flags 的低十二位，满值表示长度由 NUL 确定。 */
    private static final int PATH_LENGTH_MASK = 0xfff;
    /** v3 可在普通 flags 后附加两个字节。 */
    private static final int EXTENDED_FLAG = 0x4000;
    /** v2 和 v3 的条目按八字节对齐。 */
    private static final int ENTRY_ALIGNMENT = 8;
    /** Git 扩展由四字节签名与四字节长度引导。 */
    private static final int EXTENSION_HEADER_SIZE = 8;
    /** 索引需以 DIRC 开头。 */
    private static final int MAGIC = 0x44495243;

    /** 只提供索引检验方法。 */
    private GitIndex() {}

    /** 读取索引，只在文件确实不存在时传播 NoSuchFileException。 */
    static boolean tracks(Path index, String relativePath, String actualPath) throws IOException {
        if (!Files.isRegularFile(index, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.notExists(index, LinkOption.NOFOLLOW_LINKS)) {
                throw new NoSuchFileException(index.toString());
            }
            throw unknownFormat();
        }
        byte[] bytes = Files.readAllBytes(index);
        int end = bytes.length - HASH_SIZE;
        if (end < HEADER_SIZE || !validChecksum(bytes, end)) {
            throw unknownFormat();
        }
        var data = ByteBuffer.wrap(bytes, 0, end);
        int magic = data.getInt();
        int version = data.getInt();
        int entries = data.getInt();
        if (magic != MAGIC || (version != 2 && version != 3) || entries < 0) {
            throw unknownFormat();
        }

        byte[] path = relativePath.getBytes(StandardCharsets.UTF_8);
        byte[] actual = actualPath.getBytes(StandardCharsets.UTF_8);
        boolean tracked = false;
        for (int entry = 0; entry < entries; entry++) {
            int start = data.position();
            if (data.remaining() < ENTRY_HEADER_SIZE) {
                throw unknownFormat();
            }
            data.position(start + ENTRY_HEADER_SIZE - Short.BYTES);
            int flags = Short.toUnsignedInt(data.getShort());
            if ((flags & EXTENDED_FLAG) != 0) {
                if (version != 3 || data.remaining() < Short.BYTES) {
                    throw unknownFormat();
                }
                data.getShort();
            }
            int pathStart = data.position();
            while (data.hasRemaining() && data.get() != 0) {
                // 只按条目指定的起点寻找 NUL，不在文件中做子串匹配。
            }
            int length = data.position() - pathStart - 1;
            if (length <= 0 || bytes[data.position() - 1] != 0
                    || (flags & PATH_LENGTH_MASK) != Math.min(length, PATH_LENGTH_MASK)) {
                throw unknownFormat();
            }
            tracked |= matchesPath(bytes, pathStart, length, path) || matchesPath(bytes, pathStart, length, actual);
            while ((data.position() - start) % ENTRY_ALIGNMENT != 0) {
                if (!data.hasRemaining() || data.get() != 0) {
                    throw unknownFormat();
                }
            }
        }

        while (data.hasRemaining()) {
            if (data.remaining() < EXTENSION_HEADER_SIZE) {
                throw unknownFormat();
            }
            byte first = data.get();
            data.position(data.position() + 3);
            int size = data.getInt();
            // 小写签名的扩展必须被理解，例如拆分索引和稀疏索引。
            if (first < 'A' || first > 'Z' || size < 0 || size > data.remaining()) {
                throw unknownFormat();
            }
            data.position(data.position() + size);
        }
        return tracked;
    }

    /** 只在一个完整的索引路径区间内比较字节。 */
    private static boolean matchesPath(byte[] index, int start, int length, byte[] path) {
        return Arrays.equals(index, start, start + length, path, 0, path.length);
    }

    /** 校验完整索引并支持 Git 的 index.skipHash 所写的全零尾部。 */
    private static boolean validChecksum(byte[] bytes, int end) {
        if (Arrays.equals(bytes, end, bytes.length, new byte[HASH_SIZE], 0, HASH_SIZE)) {
            return true;
        }
        try {
            var digest = MessageDigest.getInstance("SHA-1");
            digest.update(bytes, 0, end);
            return MessageDigest.isEqual(digest.digest(), Arrays.copyOfRange(bytes, end, bytes.length));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("当前 Java 不支持 Git 索引的 SHA-1 校验", failure);
        }
    }

    /** 用统一诊断告知调用方不能可靠排除目标已被跟踪。 */
    private static IOException unknownFormat() {
        return new IOException("Git 索引格式无法识别");
    }
}
