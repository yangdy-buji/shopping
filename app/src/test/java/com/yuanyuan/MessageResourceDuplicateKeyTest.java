package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 资源文件不得重复登记同一 key（提示文案 I18N 第二阶段，设计变更 iteration-4 #277）。
 *
 * <p>Properties 加载时后出现的同名 key 静默覆盖前一个：多个切片并行往 messages.properties 追加条目时，同名 key 的不同文案会让
 * 先写的模块文案被悄悄替换，MessageResourceGuardTest 看不出来。这里逐行扫描基础文件与语言文件，重复即失败（文案相同也算，避免两处维护）。
 */
class MessageResourceDuplicateKeyTest {

    @Test
    void everyKeyIsDefinedOnce() throws Exception {
        Path dir = repoRoot().resolve("common-core/src/main/resources/i18n");
        List<String> problems = new ArrayList<>();
        try (var files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().matches("messages(_.+)?\\.properties"))
                    .sorted()
                    .toList()) {
                Map<String, Integer> seen = new HashMap<>();
                List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i).strip();
                    if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                        continue;
                    }
                    int eq = line.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String key = line.substring(0, eq).strip();
                    Integer first = seen.putIfAbsent(key, i + 1);
                    if (first != null) {
                        problems.add("%s: %s 在第 %d 行与第 %d 行重复".formatted(f.getFileName(), key, first, i + 1));
                    }
                }
            }
        }
        assertThat(problems).as("重复的资源 key").isEmpty();
    }

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve("common-core/pom.xml"))) {
            p = p.getParent();
        }
        assertThat(p).as("仓库根目录").isNotNull();
        return p;
    }
}
