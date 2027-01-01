package com.yuanyuan.spi.tck;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 契约模块的 Enforcer 规则 {@code spi-contract-pure} 真的拦第三方依赖（平台 SPI 计划 S2 验收「故意加一个 Spring 依赖构建失败」，变更
 * platform-spi #313）。不另写夹具：把契约模块的真实 POM 复制到 {@code target/it/contract-enforcer/<名>/}（与 {@code spi/<模块>/}
 * 相对仓库根的深度不同，只改 relativePath），原样一份应成功，加一个 {@code spring-context}（不存在的版本 99.0.0-s2-fixture，缺 POM 只告警，Enforcer 按坐标判）
 * 的一份应失败。用仓库根的 mvnw 离线跑 {@code validate}，方式同 {@link PackageDependencyRulesTest}。
 */
class ContractDependencyRulesTest {

    /** 不存在的高版本号：低版本号会被门禁的 trivy 按旧 Spring 的 CVE 报高危（trivy 也扫 target 下生成的 POM）。 */
    private static final String FIXTURE_VERSION = "99.0.0-s2-fixture";

    @ParameterizedTest
    @ValueSource(
            strings = {
                "shop-spi-supply",
                "shop-spi-payment",
                "shop-spi-tax",
                "shop-spi-messaging",
                "shop-spi-logistics",
                "shop-spi-support",
                "shop-spi-ai",
                "shop-spi-analytics",
                "shop-spi-trend",
                "shop-spi-publish",
                "shop-spi-invoice",
                "shop-spi-instant"
            })
    void contractModulesOnlyDependOnSpiBase(String contract) throws IOException {
        Result clean = validate(contract, "clean", pom(contract, false));
        assertThat(clean.exitCode()).as(clean.log()).isZero();
        assertThat(clean.log()).contains("BUILD SUCCESS");

        Result spring = validate(contract, "spring", pom(contract, true));
        assertThat(spring.exitCode()).as(spring.log()).isNotZero();
        assertThat(spring.log())
                .contains("BUILD FAILURE")
                .contains("spi-contract-pure")
                .contains(contract + " 只能依赖 JDK 与 shop-spi-base")
                .contains("org.springframework:spring-context:jar:" + FIXTURE_VERSION + " <--- banned");
        deleteRecursively(clean.dir());
        deleteRecursively(spring.dir());
    }

    /** 通过后删掉生成的 POM（失败时留着看日志）。 */
    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var files = Files.walk(dir)) {
            for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    private static String pom(String contract, boolean withSpring) throws IOException {
        String pom = Files.readString(
                repoRoot().resolve("spi").resolve(contract).resolve("pom.xml"), StandardCharsets.UTF_8);
        String relocated = pom.replace(
                "<relativePath>../../pom.xml</relativePath>", "<relativePath>../../../../../../pom.xml</relativePath>");
        assertThat(relocated).as("parent relativePath of " + contract).isNotEqualTo(pom);
        if (!withSpring) {
            return relocated;
        }
        String spring = "<dependency><groupId>org.springframework</groupId><artifactId>spring-context</artifactId>"
                + "<version>" + FIXTURE_VERSION + "</version></dependency>\n  </dependencies>";
        int end = relocated.indexOf("</dependencies>");
        assertThat(end).as("<dependencies> in " + contract).isPositive();
        return relocated.substring(0, end) + spring + relocated.substring(end + "</dependencies>".length());
    }

    private record Result(Path dir, int exitCode, String log) {}

    private static Result validate(String contract, String variant, String pom) throws IOException {
        Path dir = Path.of(required("shop.tck.work-dir"))
                .getParent()
                .resolve("contract-enforcer")
                .resolve(contract + "-" + variant);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("pom.xml"), pom, StandardCharsets.UTF_8);
        Path log = dir.resolve("build.log");
        ProcessBuilder pb = new ProcessBuilder(
                        List.of(repoRoot().resolve("mvnw").toString(), "-B", "-o", "-ntp", "validate"))
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        pb.environment().put("MAVEN_OPTS", "-Xmx256m");
        pb.environment().remove("MAVEN_ARGS");
        try {
            Process p = pb.start();
            if (!p.waitFor(5, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new IllegalStateException("nested maven for " + contract + " timed out");
            }
            return new Result(dir, p.exitValue(), Files.readString(log, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Path repoRoot() {
        try {
            return Path.of(required("shop.tck.repo-root")).toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String required(String name) {
        String value = System.getProperty(name);
        if (value == null) {
            throw new IllegalStateException("system property " + name + " is set by the shop-spi-tck POM (surefire)");
        }
        return value;
    }
}
