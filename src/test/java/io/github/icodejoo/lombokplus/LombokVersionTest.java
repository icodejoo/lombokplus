package io.github.icodejoo.lombokplus;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 确认处理器内部 API 使用的是经过验证的 Lombok 版本。 */
class LombokVersionTest {
    /** 未验证版本有升级提示，已验证版本保持安静。 */
    @Test
    void warnsOnUnverifiedLombokVersion() {
        assertNull(Projection.lombokVersionWarning(Projection.TESTED_LOMBOK_VERSION));
        assertEquals("lombokplus 只在 Lombok " + Projection.TESTED_LOMBOK_VERSION + " 验证过，升级后请重跑验证",
                Projection.lombokVersionWarning("0.0.0"));
    }

    /** 从实际官方 jar 的 ShadowClassLoader 读取运行时版本。 */
    @Test
    void checksResolvedLombokVersion() throws ReflectiveOperationException, java.io.IOException {
        URL jar = Path.of(System.getProperty("lombokplus.official")).toUri().toURL();
        try (var loader = new URLClassLoader(new URL[] {jar}, ClassLoader.getPlatformClassLoader())) {
            var entry = loader.loadClass("lombok.launch.Main").getDeclaredMethod("getShadowClassLoader");
            entry.setAccessible(true);
            var shadow = (ClassLoader) entry.invoke(null);
            var version = shadow.loadClass("lombok.core.Version").getMethod("getVersion").invoke(null);
            assertEquals(Projection.TESTED_LOMBOK_VERSION, version,
                    "升级 Lombok 后需重跑 jdtls 验证脚本和编译测试，再更新该常量");
        }
    }
}
