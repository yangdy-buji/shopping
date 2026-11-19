package com.yuanyuan;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.Consumer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;

/**
 * 测试共用的外部依赖模拟（门禁提速，platform-spi #89）：同一 JVM 每种只起一个容器（静态单例，同 {@link SharedMySql}、
 * {@link OpenSearchTestContainer}），各测试类拿到的是指向它的句柄。
 *
 * <p>原来各测试类在静态字段里 {@code new GenericContainer<>(…)}、在 {@code @DynamicPropertySource} 里 {@code start()}，从不 stop，
 * 一次全量门禁同时存活 30 多个容器，到 JVM 结束才由 Ryuk 回收。句柄仍是 {@link GenericContainer}，调用方照旧
 * {@code start()} / {@code getHost()} / {@code getMappedPort(…)}：
 *
 * <ul>
 *   <li>{@code start()} 确保共享容器已启动；Mailpit 的句柄第一次 {@code start()} 时清空全部邮件，等同原来每类一个新容器；
 *   <li>{@code stop()} / {@code close()} 不停共享容器（有测试在 {@code @AfterAll} 里 stop）；
 *   <li>{@code isRunning()}（本句柄已 start 且共享容器在运行）、{@code getHost()}、{@code getMappedPort(…)}、{@code getContainerId()} 指向共享容器。
 * </ul>
 *
 * <p>各依赖的隔离：stripe-mock 无状态；easypost-mock 的对象 id、运单号随机或带时间戳，测试按自己建的运单查询；MinIO 各测试类用自己的
 * bucket（凭证相同）；Mailpit 按上面清空，测试按收件人查询。不共享的：paypal-mock（各类的 client / webhook id 不同，且投递记录是全局列表）、
 * 暂停 stripe-mock 做故障演练的 TaxEngineIntegrationTest（暂停共享容器会波及别的类）、Redis（上下文的 Bean，随上下文关闭，不累积）。
 */
public final class SharedContainers {

    public static final String STRIPE_MOCK_IMAGE = "stripe/stripe-mock:v0.206.0";
    public static final String MAILPIT_IMAGE = "axllent/mailpit:v1.31.6";
    public static final String MINIO_IMAGE = "alpine/minio:RELEASE.2025-10-15T17-29-55Z";
    public static final String MINIO_USER = "minio-test";
    public static final String MINIO_PASSWORD = "minio-test-secret";

    @SuppressWarnings("resource")
    private static final GenericContainer<?> STRIPE_MOCK =
            new GenericContainer<>(STRIPE_MOCK_IMAGE).withExposedPorts(12111).waitingFor(Wait.forListeningPort());

    @SuppressWarnings("resource")
    private static final GenericContainer<?> MAILPIT = new GenericContainer<>(MAILPIT_IMAGE)
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/livez").forPort(8025));

    @SuppressWarnings("resource")
    private static final GenericContainer<?> EASYPOST_MOCK = new GenericContainer<>(new ImageFromDockerfile(
                            "shop-easypost-mock-it", false)
                    .withFileFromPath(
                            ".", Path.of("../deploy/docker/easypost-mock").toAbsolutePath()))
            .withExposedPorts(12112)
            .waitingFor(Wait.forHttp("/_mock/health"));

    @SuppressWarnings("resource")
    private static final GenericContainer<?> TREND_MOCK = new GenericContainer<>(
                    new ImageFromDockerfile("shop-trend-mock-it", false)
                            .withFileFromPath(
                                    ".", Path.of("../deploy/docker/trend-mock").toAbsolutePath()))
            .withExposedPorts(12117)
            .waitingFor(Wait.forHttp("/_mock/health"));

    @SuppressWarnings("resource")
    private static final GenericContainer<?> MINIO = new GenericContainer<>(MINIO_IMAGE)
            .withCommand("server", "/home/minio/data")
            .withEnv("MINIO_ROOT_USER", MINIO_USER)
            .withEnv("MINIO_ROOT_PASSWORD", MINIO_PASSWORD)
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));

    private SharedContainers() {}

    /** stripe-mock（端口 12111）。 */
    public static GenericContainer<?> stripeMock() {
        return new Handle(STRIPE_MOCK, null);
    }

    /** Mailpit（SMTP 1025、HTTP 8025）；句柄第一次 {@code start()} 时清空邮件。 */
    public static GenericContainer<?> mailpit() {
        return new Handle(MAILPIT, SharedContainers::clearMailpit);
    }

    /** easypost-mock（端口 12112，镜像由 deploy/docker/easypost-mock 构建）。 */
    public static GenericContainer<?> easyPostMock() {
        return new Handle(EASYPOST_MOCK, null);
    }

    /** trend-mock（端口 12117，镜像由 deploy/docker/trend-mock 构建；平台 SPI 计划 X1）。故障注入是全局状态，用完 POST /_mock/reset。 */
    public static GenericContainer<?> trendMock() {
        return new Handle(TREND_MOCK, null);
    }

    /** MinIO（端口 9000，凭证 {@link #MINIO_USER} / {@link #MINIO_PASSWORD}）；各测试类用自己的 bucket。 */
    public static GenericContainer<?> minio() {
        return new Handle(MINIO, null);
    }

    private static void clearMailpit(GenericContainer<?> server) {
        URI uri = URI.create("http://" + server.getHost() + ":" + server.getMappedPort(8025) + "/api/v1/messages");
        try (HttpClient http =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpResponse<String> res = http.send(
                    HttpRequest.newBuilder(uri)
                            .timeout(Duration.ofSeconds(10))
                            .DELETE()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                throw new IllegalStateException("清空 Mailpit 失败：HTTP " + res.statusCode() + " " + res.body());
            }
        } catch (IOException e) {
            throw new IllegalStateException("清空 Mailpit 失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("清空 Mailpit 被中断", e);
        }
    }

    /** 指向共享容器的句柄：不自己起容器，stop / close 不停共享容器。 */
    private static final class Handle extends GenericContainer<Handle> {

        private final GenericContainer<?> server;
        private final Consumer<GenericContainer<?>> onFirstStart;
        private boolean started;

        Handle(GenericContainer<?> server, Consumer<GenericContainer<?>> onFirstStart) {
            // 镜像名只为满足构造器，句柄本身从不启动
            super(DockerImageName.parse("shop-shared-container-handle"));
            this.server = server;
            this.onFirstStart = onFirstStart;
        }

        @Override
        public synchronized void start() {
            synchronized (server) {
                if (!server.isRunning()) {
                    server.start();
                }
            }
            if (!started) {
                started = true;
                if (onFirstStart != null) {
                    onFirstStart.accept(server);
                }
            }
        }

        @Override
        public void stop() {
            // 共享容器由 Ryuk 在 JVM 退出后清理
        }

        @Override
        public void close() {
            stop();
        }

        @Override
        public synchronized boolean isRunning() {
            return started && server.isRunning();
        }

        @Override
        public String getHost() {
            return server.getHost();
        }

        @Override
        public Integer getMappedPort(int originalPort) {
            return server.getMappedPort(originalPort);
        }

        @Override
        public Integer getFirstMappedPort() {
            return server.getFirstMappedPort();
        }

        @Override
        public String getContainerId() {
            return server.getContainerId();
        }
    }
}
