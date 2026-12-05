package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 应用配置里 SPI 连接凭证引用的缺省值（{@code ${X_REF:env:…}} / {@code ${X_REF:secret:…}}）写法都合法。
 *
 * <p>凭证引用在应用启动时才校验（{@code SpiConnections}），只在某个 profile 才加载的写错的缺省值（如中国站 cn profile）
 * 不会被平常的测试碰到，部署时才启动失败（cn-#50 部署 m6 时发现 {@code env:} 后写了带连字符的属性名）。
 */
class CredentialRefDefaultsTest {

    private static final Pattern DEFAULT_REF =
            Pattern.compile("\\$\\{[A-Z0-9_]+_REF:((?:env|secret):[^}\\s]*(?:\\$\\{[^}]*}[^}\\s]*)*)}");

    @Test
    void credentialRefDefaultsInApplicationConfigAreValid() throws IOException {
        List<String> checked = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("src/main/resources"))) {
            for (Path file : files.filter(p -> p.getFileName().toString().matches("application.*\\.ya?ml"))
                    .toList()) {
                Matcher m = DEFAULT_REF.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (m.find()) {
                    // secret 路径里的 ${shop.env} 等占位符在运行时解析，校验时换成固定段
                    String ref = m.group(1).replaceAll("\\$\\{[^}]*}", "x");
                    CredentialRefs.validate(ref);
                    checked.add(file.getFileName() + ": " + ref);
                }
            }
        }
        assertThat(checked).anyMatch(s -> s.startsWith("application-cn.yml: env:"));
    }
}
