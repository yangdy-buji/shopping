package com.yuanyuan;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.test.context.DynamicPropertyRegistry;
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
 * <p>各依赖的隔离：stripe-mock 无状态；easypost-mock 的对象 id、运单号随机或带时间戳，测试按自己建的运单查询；cj-mock 的订单按测试自己的采购单号区分；MinIO 各测试类用自己的
 * bucket（凭证相同）；Mailpit 按上面清空，测试按收件人查询。不共享的：paypal-mock（各类的 client / webhook id 不同，且投递记录是全局列表）、
 * 暂停 stripe-mock 做故障演练的 TaxEngineIntegrationTest（暂停共享容器会波及别的类）。
 *
 * <p>Redis（platform-spi #388）：整个 JVM 一个 redis 容器，{@link #redis()} 每调用一次分配一个新的 database 编号（单调递增、不复用，容器以
 * {@code --databases 1024} 启动，用尽直接报错），测试上下文用 {@code @Bean DataRedisConnectionDetails redis()} 返回它（替代原来的
 * {@code @ServiceConnection} 容器 Bean：ServiceConnection 的连接信息固定 0 号库）。不用「启动时 FLUSHDB」：上一个上下文在下一个启动之后才被缓存
 * 淘汰（spring.properties 缓存 1 个），期间它的后台调度仍在写，嵌套测试类还会复用缓存的上下文，清空会抹掉它们的会话与计数。按 database 隔离的有：限流与风控计数、OTP、幂等键、会话（Spring Session 按连接工厂的
 * database 订阅 {@code __keyevent@<db>__:*} 与会话事件频道）；ShedLock 用 JDBC，本就按库隔离。pub/sub 不分库：进程内缓存失效广播
 * {@code shop:cache-evict:*} 会送达所有存活的上下文，回调只是清本地缓存（DisplayPriceCache、PreviewCache），多清一次只会回源读自己的库，不影响结果。
 * 仍用独占 redis 容器的：RiskIntegrationTest（{@code CLIENT PAUSE ... ALL} 会冻住所有上下文）、RedisManagedModeIntegrationTest
 * （{@code rename-command CONFIG}）、RedisSlowAtStartup / RedisDownAtStartup（经 TCP 代理、断开或看 {@code PUBSUB CHANNELS}）。
 *
 * <p>所有共享容器启动失败重试 3 次、就绪等待 2 分钟（platform-spi #388）：Colima 的 ssh 端口转发偶发「Timed out waiting for container port to open」。
 */
public final class SharedContainers {

    public static final String STRIPE_MOCK_IMAGE = "stripe/stripe-mock:v0.206.0";
    public static final String MAILPIT_IMAGE = "axllent/mailpit:v1.31.6";
    public static final String MINIO_IMAGE = "alpine/minio:RELEASE.2025-10-15T17-29-55Z";
    public static final String MINIO_USER = "minio-test";
    public static final String MINIO_PASSWORD = "minio-test-secret";
    public static final String REDIS_IMAGE = "redis:7.4-alpine";
    public static final int REDIS_DATABASES = 1024;

    /** 共享容器启动失败的重试次数与就绪等待（Colima ssh 端口转发偶发超时）。 */
    static final int STARTUP_ATTEMPTS = 3;

    static final Duration STARTUP_TIMEOUT = Duration.ofMinutes(2);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> STRIPE_MOCK = new GenericContainer<>(STRIPE_MOCK_IMAGE)
            .withExposedPorts(12111)
            .waitingFor(Wait.forListeningPort().withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> MAILPIT = new GenericContainer<>(MAILPIT_IMAGE)
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/livez").forPort(8025).withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> EASYPOST_MOCK = new GenericContainer<>(new ImageFromDockerfile(
                            "shop-easypost-mock-it", false)
                    .withFileFromPath(
                            ".", Path.of("../deploy/docker/easypost-mock").toAbsolutePath()))
            .withExposedPorts(12112)
            .waitingFor(Wait.forHttp("/_mock/health").withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> TREND_MOCK = new GenericContainer<>(
                    new ImageFromDockerfile("shop-trend-mock-it", false)
                            .withFileFromPath(
                                    ".", Path.of("../deploy/docker/trend-mock").toAbsolutePath()))
            .withExposedPorts(12117)
            .waitingFor(Wait.forHttp("/_mock/health").withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> CJ_MOCK = new GenericContainer<>(new ImageFromDockerfile(
                            "shop-cj-mock-it", false)
                    .withFileFromPath(".", Path.of("../deploy/docker/cj-mock").toAbsolutePath()))
            .withExposedPorts(12116)
            .waitingFor(Wait.forHttp("/_mock/health").withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> AYRSHARE_MOCK = new GenericContainer<>(new ImageFromDockerfile(
                            "shop-ayrshare-mock-it", false)
                    .withFileFromPath(
                            ".", Path.of("../deploy/docker/ayrshare-mock").toAbsolutePath()))
            .withExposedPorts(12118)
            .waitingFor(Wait.forHttp("/_mock/health").withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> ZERNIO_MOCK = new GenericContainer<>(
                    new ImageFromDockerfile("shop-zernio-mock-it", false)
                            .withFileFromPath(
                                    ".", Path.of("../deploy/docker/zernio-mock").toAbsolutePath()))
            .withExposedPorts(12119)
            .waitingFor(Wait.forHttp("/_mock/health").withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> MINIO = new GenericContainer<>(MINIO_IMAGE)
            .withCommand("server", "/home/minio/data")
            .withEnv("MINIO_ROOT_USER", MINIO_USER)
            .withEnv("MINIO_ROOT_PASSWORD", MINIO_PASSWORD)
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000).withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    /** 不落盘（--save "" 、不开 AOF）；keyspace 通知同 compose（会话索引清理依赖过期 / 删除事件）。 */
    @SuppressWarnings("resource")
    private static final GenericContainer<?> REDIS = new GenericContainer<>(REDIS_IMAGE)
            .withCommand(
                    "redis-server",
                    "--notify-keyspace-events",
                    "Egx",
                    "--databases",
                    String.valueOf(REDIS_DATABASES),
                    "--save",
                    "",
                    "--appendonly",
                    "no")
            .withExposedPorts(6379)
            .waitingFor(Wait.forListeningPort().withStartupTimeout(STARTUP_TIMEOUT))
            .withStartupAttempts(STARTUP_ATTEMPTS);

    private static final AtomicInteger REDIS_DB = new AtomicInteger();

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

    /**
     * cj-mock（端口 12116，镜像由 deploy/docker/cj-mock 构建；平台 SPI 计划 S5）。API Key / openId 为模拟服务缺省的 {@code mock_cj_api_key} /
     * {@code mock_cj_open_id}；没有回调地址（webhook 只记录，测试从 {@code /_mock/webhooks} 取报文与签名重放到收件箱）。订单号由各测试自己生成。
     */
    public static GenericContainer<?> cjMock() {
        return new Handle(CJ_MOCK, null);
    }

    /** ayrshare-mock（端口 12118，镜像由 deploy/docker/ayrshare-mock 构建；平台 SPI 计划 G3）。帖子、已连接平台与故障是全局状态，用前 POST /_mock/reset。 */
    public static GenericContainer<?> ayrshareMock() {
        return new Handle(AYRSHARE_MOCK, null);
    }

    /** zernio-mock（端口 12119，镜像由 deploy/docker/zernio-mock 构建；平台 SPI 计划 G3）。状态同上，用前 POST /_mock/reset。 */
    public static GenericContainer<?> zernioMock() {
        return new Handle(ZERNIO_MOCK, null);
    }

    /** MinIO（端口 9000，凭证 {@link #MINIO_USER} / {@link #MINIO_PASSWORD}）；各测试类用自己的 bucket。 */
    public static GenericContainer<?> minio() {
        return new Handle(MINIO, null);
    }

    /**
     * 共享 Redis 上一个新的 database（编号不复用）。测试上下文里写 {@code @Bean DataRedisConnectionDetails redis() { return SharedContainers.redis(); }}；
     * 用 {@code @DynamicPropertySource} 注册连接的测试类用 {@link RedisDatabase#register(DynamicPropertyRegistry)}。容器在第一次取连接信息时才启动。
     */
    public static RedisDatabase redis() {
        int db = REDIS_DB.getAndIncrement();
        if (db >= REDIS_DATABASES) {
            throw new IllegalStateException("共享 Redis 的 database 已用尽（" + REDIS_DATABASES + "）：调大 REDIS_DATABASES");
        }
        return new RedisDatabase(db);
    }

    private static GenericContainer<?> started(GenericContainer<?> server) {
        synchronized (server) {
            if (!server.isRunning()) {
                server.start();
            }
        }
        return server;
    }

    /** 共享 Redis 上的一个 database：作 Spring Boot 的 Redis 连接信息 Bean，或注册成 spring.data.redis.* 属性。 */
    public static final class RedisDatabase implements DataRedisConnectionDetails {

        private final int database;

        private RedisDatabase(int database) {
            this.database = database;
        }

        public int database() {
            return database;
        }

        public String host() {
            return started(REDIS).getHost();
        }

        public int port() {
            return started(REDIS).getMappedPort(6379);
        }

        @Override
        public Standalone getStandalone() {
            return Standalone.of(host(), port(), database);
        }

        /** 注册 spring.data.redis.host / port / database（取值时才启动容器）。 */
        public void register(DynamicPropertyRegistry registry) {
            registry.add("spring.data.redis.host", this::host);
            registry.add("spring.data.redis.port", this::port);
            registry.add("spring.data.redis.database", this::database);
        }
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
            started(server);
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
