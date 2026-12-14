package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetFilter;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.application.AgentTestAccess;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.storage.S3ObjectStorage;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.ImportSourceProductCommand;
import com.yuanyuan.supply.api.SourceCatalogApi.VariantInput;
import com.yuanyuan.supply.api.SupplierAdminApi;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 素材外部图片转存（平台 SPI 计划 G1b，platform-spi #730–#735），MySQL + Redis + MinIO，图片由本测试的本地 HTTP 服务提供
 * （{@code shop.listing.images.allow-private-hosts=true}；内网地址被拒见 {@link AssetRehostPrivateAddressIntegrationTest}）：
 *
 * <ul>
 *   <li>{@code rehostStoresObjectAndFillsMetadata}：货源图片入库即入队（不阻塞），一轮转存后 s3_key 为 {@code assets/<sha256>.png}、
 *       sha256 与宽高落库，公开地址匿名可读（桶策略含 assets/）；
 *   <li>{@code duplicateImagesShareOneObject}：两个地址返回同一张图，共用同一对象 key，后一行 duplicate_of 指向前一行；按 sha256 登记返回已有行；
 *   <li>{@code temporaryFailureIsRetried}：先 503，记 PENDING、attempts 1、下次时间推后；恢复后到点再跑一轮成功；
 *   <li>{@code switchedOffLibraryDoesNotRehost}：开关关闭时不处理。
 * </ul>
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.listing.images.allow-private-hosts=true"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AssetRehostIntegrationTest {

    static final GenericContainer<?> MINIO = SharedContainers.minio();
    static final String BUCKET = "asset-rehost-test";
    static HttpServer images;
    static final Map<String, byte[]> BODIES = new ConcurrentHashMap<>();
    static final Map<String, Integer> STATUSES = new ConcurrentHashMap<>();

    static {
        MINIO.start();
    }

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry r) {
        String endpoint = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
        r.add("shop.storage.s3.endpoint", () -> endpoint);
        r.add("shop.storage.s3.public-endpoint", () -> endpoint);
        r.add("shop.storage.s3.access-key", () -> SharedContainers.MINIO_USER);
        r.add("shop.storage.s3.secret-key", () -> SharedContainers.MINIO_PASSWORD);
        r.add("shop.storage.s3.bucket", () -> BUCKET);
        r.add("shop.storage.s3.auto-create-bucket", () -> "true");
    }

    @BeforeAll
    static void startImages() {
        try {
            images = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        images.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            Integer status = STATUSES.get(path);
            byte[] b = BODIES.get(path);
            if (status != null) {
                ex.sendResponseHeaders(status, -1);
            } else if (b == null) {
                ex.sendResponseHeaders(404, -1);
            } else {
                ex.getResponseHeaders().add("Content-Type", "image/png");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(b);
                }
            }
            ex.close();
        });
        images.start();
    }

    @AfterAll
    static void stopImages() {
        images.stop(0);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @Autowired
    AssetApi assets;

    @Autowired
    SourceCatalogApi catalog;

    @Autowired
    SupplierAdminApi suppliers;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    ObjectStorage storage;

    @Autowired
    ApplicationContext ctx;

    final HttpClient anon = HttpClient.newHttpClient();

    static String url(String path) {
        return "http://127.0.0.1:" + images.getAddress().getPort() + path;
    }

    static byte[] png(int w, int h, Color color) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(img, "png", out);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    /**
     * 桶由启动线程 storage-bucket-init 异步创建；新拉起的 MinIO（如 GitHub 托管 runner）上第一次转存可能早于建桶完成，
     * 报 NoSuchBucket 记为 STORAGE_ERROR 并排到下一轮。先确认桶可用再开始。
     */
    @BeforeEach
    void bucketReady() {
        S3ObjectStorage s3 = (S3ObjectStorage) storage;
        await().atMost(Duration.ofSeconds(30)).until(s3::ensureBucket);
    }

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }

    long newSupplier() {
        return suppliers.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "G1B" + (System.nanoTime() % 1000000),
                "G1b image supplier",
                "manual",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "OFFLINE",
                "US",
                null,
                3,
                null,
                1L));
    }

    void importWithImages(String extProductId, long supplierId, List<String> urls) {
        catalog.importProduct(new ImportSourceProductCommand(
                supplierId,
                extProductId,
                "Lamp " + extProductId,
                null,
                Map.of(),
                List.of(new VariantInput(
                        extProductId + "-V1", "SKU-" + extProductId, Map.of(), 500, null, null, Money.usd("7.50"))),
                1L,
                urls));
    }

    List<AssetView> assetsOf(long supplierId, int expected) {
        await().atMost(Duration.ofSeconds(20)).until(() -> list(supplierId).size() == expected);
        return list(supplierId).stream()
                .sorted(Comparator.comparingLong(AssetView::assetId))
                .toList();
    }

    List<AssetView> list(long supplierId) {
        return assets.list(new AssetFilter(AssetApi.SOURCE_SUPPLIER_PREFIX + supplierId, null, null, null, 1, 100))
                .items();
    }

    int rehostRound() {
        return AgentTestAccess.rehostDueAssets(ctx);
    }

    Map<String, Object> queueRow(long assetId) {
        return jdbc.sql(
                        "SELECT status, attempts, failure, next_at, duplicate_of FROM agt_asset_rehost WHERE asset_id = ?")
                .param(assetId)
                .query()
                .singleRow();
    }

    @Test
    void rehostStoresObjectAndFillsMetadata() throws Exception {
        flag("agent.assets", true);
        byte[] img = png(320, 200, Color.BLUE);
        BODIES.put("/s1/main.png", img);
        long s = newSupplier();
        importWithImages("G1B-P1", s, List.of(url("/s1/main.png")));
        AssetView before = assetsOf(s, 1).getFirst();
        assertThat(before.rehostStatus()).isEqualTo("PENDING");
        assertThat(before.s3Key()).isNull();

        while (rehostRound() > 0) {
            // 处理完本轮全部到期行
        }

        AssetView a = assets.get(before.assetId());
        String sha = Hashes.sha256Hex(img);
        assertThat(a.rehostStatus()).isEqualTo("DONE");
        assertThat(a.s3Key()).isEqualTo("assets/" + sha + ".png");
        assertThat(a.sha256()).isEqualTo(sha);
        assertThat(a.width()).isEqualTo(320);
        assertThat(a.height()).isEqualTo(200);
        assertThat(a.duplicateOf()).isNull();
        assertThat(a.sourceUrl()).isEqualTo(url("/s1/main.png"));
        assertThat(a.version()).isEqualTo(before.version()); // 回填不动授权的版本号
        // 公开前缀 assets/ 匿名可读（桶策略），内容与原图一致
        HttpResponse<byte[]> got = anon.send(
                HttpRequest.newBuilder(URI.create(storage.publicUrl(a.s3Key()))).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(got.statusCode()).isEqualTo(200);
        assertThat(got.body()).isEqualTo(img);
        assertThat(queueRow(a.assetId())).containsEntry("attempts", 1);
    }

    @Test
    void duplicateImagesShareOneObject() {
        flag("agent.assets", true);
        byte[] img = png(100, 100, Color.GREEN);
        BODIES.put("/s2/front.png", img);
        BODIES.put("/s2/front-copy.png", img);
        long s = newSupplier();
        importWithImages("G1B-P2", s, List.of(url("/s2/front.png"), url("/s2/front-copy.png")));
        assetsOf(s, 2);

        while (rehostRound() > 0) {
            // 处理完本轮全部到期行
        }

        List<AssetView> rows = assetsOf(s, 2);
        String sha = Hashes.sha256Hex(img);
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.rehostStatus()).isEqualTo("DONE");
            assertThat(r.s3Key()).isEqualTo("assets/" + sha + ".png");
            assertThat(r.sha256()).isEqualTo(sha);
        });
        assertThat(rows.get(0).duplicateOf()).isNull();
        assertThat(rows.get(1).duplicateOf()).isEqualTo(rows.get(0).assetId());

        // 按内容哈希登记同一张图：返回已转存的那一行，不新增
        AssetView again = assets.register(new RegisterAssetCommand(
                "IMAGE",
                null,
                "assets/" + sha + ".png",
                sha,
                100,
                100,
                AssetApi.SOURCE_OWN,
                null,
                null,
                null,
                null,
                null,
                1L));
        assertThat(again.assetId()).isEqualTo(rows.get(0).assetId());
        assertThat(assetsOf(s, 2)).hasSize(2);
    }

    @Test
    void temporaryFailureIsRetried() {
        flag("agent.assets", true);
        byte[] img = png(64, 48, Color.RED);
        BODIES.put("/s3/flaky.png", img);
        STATUSES.put("/s3/flaky.png", 503);
        long s = newSupplier();
        importWithImages("G1B-P3", s, List.of(url("/s3/flaky.png")));
        long id = assetsOf(s, 1).getFirst().assetId();

        while (rehostRound() > 0) {
            // 处理完本轮全部到期行
        }
        Map<String, Object> q = queueRow(id);
        assertThat(q)
                .containsEntry("status", "PENDING")
                .containsEntry("attempts", 1)
                .containsEntry("failure", "HTTP_ERROR");
        assertThat(assets.get(id).s3Key()).isNull();
        // 未到下次时间：不处理
        while (rehostRound() > 0) {
            // 别的测试的行
        }
        assertThat(queueRow(id)).containsEntry("attempts", 1);

        STATUSES.remove("/s3/flaky.png");
        jdbc.sql("UPDATE agt_asset_rehost SET next_at = UTC_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE asset_id = ?")
                .param(id)
                .update();
        while (rehostRound() > 0) {
            // 处理完本轮全部到期行
        }
        AssetView a = assets.get(id);
        assertThat(a.rehostStatus()).isEqualTo("DONE");
        assertThat(a.sha256()).isEqualTo(Hashes.sha256Hex(img));
        assertThat(a.width()).isEqualTo(64);
        assertThat(a.height()).isEqualTo(48);
        assertThat(queueRow(id)).containsEntry("attempts", 2);
        assertThat(queueRow(id).get("failure")).isNull();
    }

    @Test
    void switchedOffLibraryDoesNotRehost() {
        flag("agent.assets", false);
        try {
            BODIES.put("/s4/off.png", png(20, 20, Color.YELLOW));
            long s = newSupplier();
            importWithImages("G1B-P4", s, List.of(url("/s4/off.png")));
            long id = assetsOf(s, 1).getFirst().assetId();
            assertThat(rehostRound()).isZero();
            assertThat(assets.get(id).rehostStatus()).isEqualTo("PENDING");
            assertThat(assets.get(id).s3Key()).isNull();
        } finally {
            flag("agent.assets", true);
        }
    }
}
