package com.yuanyuan.spi.tck;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 包模块依赖方向的 Enforcer 规则真的让构建失败（平台 SPI 计划 R5 验收，变更 platform-spi #231）。
 *
 * <p>夹具在 {@code src/test/enforcer-fixtures/<名>/}：父 POM 是 plugins/pom.xml，带 BusinessPlugin 服务文件以激活 profile
 * {@code bmf-plugin-package}，依赖用不存在的版本 {@code 0.0.0-r5-fixture}（Maven 收集依赖时缺 POM 只告警，Enforcer 照样按坐标判，
 * 不依赖本机仓库里有没有别的分支装的快照）。复制到 {@code target/it/enforcer/<名>/}（与源目录同深度，relativePath 不变）后用仓库根的
 * mvnw 离线跑 {@code validate}，断言退出码与 Enforcer 的提示文本。
 */
class PackageDependencyRulesTest {

    private static Path repoRoot;
    private static Path workDir;

    @BeforeAll
    static void copyFixtures() throws IOException {
        repoRoot = Path.of(required("shop.tck.repo-root")).toRealPath();
        Path fixtures = Path.of(required("shop.tck.fixtures-dir"));
        workDir = Path.of(required("shop.tck.work-dir"));
        deleteRecursively(workDir);
        try (Stream<Path> files = Files.walk(fixtures)) {
            for (Path source : files.toList()) {
                Path target = workDir.resolve(fixtures.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(source, target);
                }
            }
        }
    }

    @Test
    void contractsBmfThirdPartyLibrariesAndTestScopeAreAllowed() {
        Result r = validate("allowed");

        assertThat(r.exitCode()).as(r.log()).isZero();
        assertThat(r.log()).contains("BUILD SUCCESS");
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
        "platform-common, com.yuanyuan:shop-common, R5 plugin-dependencies",
        "platform-module, com.yuanyuan:trade, R5 plugin-dependencies",
        "other-package, com.yuanyuan:shop-plugin-payment-stripe, R5 plugin-dependencies",
        "spi-runtime, com.yuanyuan:shop-spi-runtime, R5 plugin-runtime-tck",
        "tck-compile, com.yuanyuan:shop-spi-tck, R5 plugin-runtime-tck"
    })
    void forbiddenDependenciesFailTheBuild(String fixture, String banned, String rule) {
        Result r = validate(fixture);

        assertThat(r.exitCode()).as(r.log()).isNotZero();
        assertThat(r.log())
                .contains("BUILD FAILURE")
                .contains("maven-enforcer-plugin")
                .contains("[" + rule + "]")
                .contains(banned + ":jar:0.0.0-r5-fixture <--- banned");
    }

    private record Result(int exitCode, String log) {}

    private static Result validate(String fixture) {
        Path dir = workDir.resolve(fixture);
        Path log = workDir.resolve(fixture + ".log");
        ProcessBuilder pb = new ProcessBuilder(
                        List.of(repoRoot.resolve("mvnw").toString(), "-B", "-o", "-ntp", "validate"))
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        pb.environment().put("MAVEN_OPTS", "-Xmx256m");
        pb.environment().remove("MAVEN_ARGS");
        try {
            Process p = pb.start();
            if (!p.waitFor(5, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new IllegalStateException("nested maven for " + fixture + " timed out");
            }
            return new Result(p.exitValue(), Files.readString(log, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String required(String name) {
        String value = System.getProperty(name);
        if (value == null) {
            throw new IllegalStateException("system property " + name + " is set by the shop-spi-tck POM (surefire)");
        }
        return value;
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
