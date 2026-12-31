package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.SaveB2bCategoryCommand;
import com.yuanyuan.b2b.api.KbAdminApi;
import com.yuanyuan.b2b.api.KbAdminApi.SaveKbDraftCommand;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingAdminApi.SaveListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.api.PublishTrigger;
import com.yuanyuan.b2b.api.SitePublishApi;
import com.yuanyuan.b2b.api.SitePublishApi.PublishRunView;
import com.yuanyuan.b2b.api.SitePublishApi.PublishStatusView;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.b2b.application.B2bTestAccess;
import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.domain.SiteStorageException;
import com.yuanyuan.b2b.infrastructure.RedirectRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.ProductType;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.LoggerFactory;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * B2B 步 1 T5：站点快照发布（MinIO 当 R2，本地桩当 Pages 部署钩子与站点）。worker 的任务在 web 测试上下文里不存在，
 * 经 {@link B2bTestAccess} 一轮一轮推进；时间靠改库里的时间列。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bPublishIntegrationTest {

    static final long OP = 7101L;
    static final String SRC_BUCKET = "b2b-publish-src";
    static final String SITE_BUCKET = "b2b-publish-site";
    static final String PREFIX = "it/";
    static final String HOOK_PATH = "/deploy_hooks/it-very-secret-id";
    static final GenericContainer<?> MINIO = SharedContainers.minio();

    static HttpServer web;
    static final AtomicInteger HOOKS = new AtomicInteger();
    static final AtomicInteger PROBES = new AtomicInteger();
    static volatile int hookStatus = 200;
    static volatile String liveVersion = "none";

    static {
        MINIO.start();
        try {
            web = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        web.createContext(HOOK_PATH, ex -> {
            HOOKS.incrementAndGet();
            ex.sendResponseHeaders(hookStatus, -1);
            ex.close();
        });
        web.createContext("/build-info.json", ex -> {
            PROBES.incrementAndGet();
            byte[] b = ("{\"catalogVersion\":\"" + liveVersion + "\"}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        web.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        String endpoint = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
        String base = "http://127.0.0.1:" + web.getAddress().getPort();
        r.add("shop.storage.s3.endpoint", () -> endpoint);
        r.add("shop.storage.s3.public-endpoint", () -> endpoint);
        r.add("shop.storage.s3.access-key", () -> SharedContainers.MINIO_USER);
        r.add("shop.storage.s3.secret-key", () -> SharedContainers.MINIO_PASSWORD);
        r.add("shop.storage.s3.bucket", () -> SRC_BUCKET);
        r.add("shop.storage.s3.auto-create-bucket", () -> "true");
        r.add("shop.b2b.site-storage.endpoint", () -> endpoint);
        r.add("shop.b2b.site-storage.bucket", () -> SITE_BUCKET);
        r.add("shop.b2b.site-storage.prefix", () -> PREFIX);
        r.add("shop.b2b.site-storage.access-key", () -> SharedContainers.MINIO_USER);
        r.add("shop.b2b.site-storage.secret-key", () -> SharedContainers.MINIO_PASSWORD);
        // 图片第二次看到内容没变就用缓存（缺省 30 分钟，见 SiteMediaCache）
        r.add("shop.b2b.media-settle", () -> "PT0S");
        r.add("shop.b2b.site-url", () -> base);
        r.add("shop.channel.site-deploy.hooks.voyageseek", () -> base + HOOK_PATH);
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
    ApplicationContext ctx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    CategoryAdminApi categories;

    @Autowired
    ListingAdminApi listings;

    @Autowired
    KbAdminApi kb;

    @Autowired
    SitePublishApi publish;

    @Autowired
    CatalogAdminApi catalog;

    @MockitoSpyBean
    ObjectStorage storage;

    @Autowired
    DbFeatureFlags flags;

    @MockitoSpyBean
    SiteStorage site;

    @MockitoSpyBean
    RedirectRepository redirects;

    @MockitoSpyBean
    com.yuanyuan.channel.open.api.SiteDeployApi deploy;

    @MockitoSpyBean
    com.yuanyuan.b2b.infrastructure.PublishRequestRepository requests;

    @MockitoSpyBean
    com.yuanyuan.b2b.infrastructure.PublishRunRepository runRepo;

    S3Client s3;
    long leaf;
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    final Logger b2bLog = (Logger) LoggerFactory.getLogger("com.yuanyuan.b2b");

    @BeforeAll
    void setUp() {
        s3 = S3Client.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(SharedContainers.MINIO_USER, SharedContainers.MINIO_PASSWORD)))
                .endpointOverride(URI.create("http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000)))
                .forcePathStyle(true)
                .httpClient(UrlConnectionHttpClient.create())
                .build();
        s3.createBucket(b -> b.bucket(SITE_BUCKET));
        long root = backendCategory(0, "B2B Publish Root " + uid());
        leaf = backendCategory(root, "B2B Publish Leaf " + uid());
    }

    @AfterAll
    void tearDown() {
        s3.close();
        web.stop(0);
    }

    /** 每个用例从空目录、空桶、没有发布记录开始；开关打开。 */
    @BeforeEach
    void reset() {
        for (String t : List.of(
                "b2b_publish_run_product",
                "b2b_publish_run",
                "b2b_listing_media",
                "b2b_listing_product",
                "b2b_listing",
                "b2b_category_rel",
                "b2b_category",
                "b2b_kb_version",
                "b2b_kb_article",
                "b2b_redirect")) {
            jdbc.sql("DELETE FROM " + t).update();
        }
        clearDirty();
        for (S3Object o : objects()) {
            s3.deleteObject(d -> d.bucket(SITE_BUCKET).key(o.key()));
        }
        HOOKS.set(0);
        PROBES.set(0);
        hookStatus = 200;
        liveVersion = "none";
        flag(true);
        B2bTestAccess.resetWatch(ctx);
        appender.list.clear();
        appender.start();
        b2bLog.addAppender(appender);
    }

    @AfterEach
    void detach() {
        b2bLog.detachAppender(appender);
    }

    // ---------------------------------------------------------------- 发布

    @Test
    void publishHappyPath() throws Exception {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(1)); // 同一张图，只存一份
        kbArticle("faq-1", true);
        kbArticle("draft-only", false);
        long id = publish.request(OP);
        assertThat(run(id).status()).isEqualTo(PublishRunStatus.BUILDING);
        assertThat(run(id).buildingAt()).isNull();
        assertThat(HOOKS).hasValue(0);
        assertThat(publishOnce()).isTrue();

        PublishRunView r = run(id);
        assertThat(r.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(r.trigger()).isEqualTo(PublishTrigger.MANUAL);
        assertThat(r.triggerBy()).isEqualTo(OP);
        assertThat(r.catalogVersion()).matches("\\d{8}T\\d{6}Z-[0-9a-f]{8}");
        assertThat(r.failCode()).isNull();
        assertThat(HOOKS).hasValue(1);
        assertThat(dirty()).isZero();

        String snapshot = object("snapshots/" + r.catalogVersion() + ".json");
        String hash = B2bTestAccess.validHash(snapshot);
        assertThat(hash)
                .isEqualTo(r.contentSha256())
                .startsWith(r.catalogVersion().substring(17));
        JsonNode latest = json.readTree(object("latest.json"));
        assertThat(latest.propertyNames()).containsExactlyInAnyOrder("catalogVersion", "key", "contentSha256");
        assertThat(latest.get("catalogVersion").asString()).isEqualTo(r.catalogVersion());
        assertThat(latest.get("key").asString()).isEqualTo(PREFIX + "snapshots/" + r.catalogVersion() + ".json");
        assertThat(latest.get("contentSha256").asString()).isEqualTo(hash);

        JsonNode s = json.readTree(snapshot);
        assertThat(s.get("listings")).hasSize(2);
        assertThat(s.get("kb")).hasSize(1);
        String key = s.get("listings").get(0).get("images").get(0).get("key").asString();
        assertThat(key).isEqualTo("media/" + Hashes.sha256Hex(png(1)) + ".png");
        assertThat(bytes(key)).isEqualTo(png(1));
        assertThat(s3.headObject(h -> h.bucket(SITE_BUCKET).key(PREFIX + key)).contentType())
                .isEqualTo("image/png");
        assertThat(keys()).hasSize(4).allMatch(k -> k.startsWith(PREFIX));
        // 公开内容里没有内部 id、操作人、原始对象 key
        assertThat(snapshot)
                .doesNotContain(String.valueOf(a.id()))
                .doesNotContain(String.valueOf(a.productId()))
                .doesNotContain("product/2026")
                // 按完整的值查：4 位操作人 id 会碰巧出现在哈希（如 37101f1d）或时间里
                .doesNotContainPattern("(?<![0-9A-Za-z])" + OP + "(?![0-9A-Za-z])");
        dump(snapshot);
    }

    @Test
    void unchangedIsSkipped() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        List<String> before = keys();
        long id = publish.request(OP);
        markDirty();
        publishOnce();
        PublishRunView r = run(id);
        assertThat(r.status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertThat(r.catalogVersion()).isNull();
        assertThat(HOOKS).hasValue(1);
        assertThat(keys()).isEqualTo(before);
        assertThat(dirty()).isZero();
        assertThat(publish.status().liveVersion()).isEqualTo(first.catalogVersion());
        // 线上版本改了内容就不跳过
        editTitle("VS-1", "Changed");
        assertThat(publishNow().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
    }

    /** 发了但没成功（钩子失败、到时限没上线）的，原样重发不能被“内容没变”挡住。 */
    @Test
    void identicalRepublishAfterFailureIsNotSkipped() {
        listing("VS-1", png(1));
        hookStatus = 500;
        PublishRunView failed = exhaustHook(publishNow());
        assertThat(failed.status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(failed.failCode()).isEqualTo(PublishFailCode.HOOK_FAILED);
        assertThat(failed.failDetail()).isEqualTo("http-500");
        assertThat(dirty()).as("没成功不清标记").isEqualTo(1);
        assertAlerted(1);
        hookStatus = 200;
        PublishRunView second = publishNow();
        assertThat(second.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(second.contentSha256()).isEqualTo(failed.contentSha256());
        expireTwice(second.id());
        assertThat(run(second.id()).status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(publishNow().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        // 等待上线的同样内容：跳过
        assertThat(publishNow().status()).isEqualTo(PublishRunStatus.SKIPPED);
    }

    @Test
    void mediaUploadFailureLeavesLatestUntouched() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        String latest = object("latest.json");
        listing("VS-2", png(2));
        doThrow(new SiteStorageException("put S3Exception 503"))
                .when(site)
                .putIfAbsent(startsWith("media/"), any(), any());
        PublishRunView r = publishNow();
        assertThat(r.status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(r.failCode()).isEqualTo(PublishFailCode.STORAGE_FAILED);
        assertThat(object("latest.json")).isEqualTo(latest);
        assertThat(HOOKS).hasValue(1);
        assertThat(dirty()).isEqualTo(1);
        assertAlerted(1);
        org.mockito.Mockito.reset(site);
        PublishRunView next = publishNow();
        assertThat(next.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("latest.json")).contains(next.catalogVersion());
        assertThat(dirty()).isZero();
    }

    /** 读不到的图、真实类型不对的图、空目录、站点会拒绝的跳转：不上传任何东西。 */
    @Test
    void invalidContentUploadsNothing() {
        // 从没发布过的站点没有内容可发：跳过，不算失败、不告警（终审 M1）
        assertSkippedWithoutUpload(PublishFailCode.EMPTY_CATEGORIES);
        long cat = category("gifts");
        assertSkippedWithoutUpload(PublishFailCode.EMPTY_LISTINGS);
        Item ok = listing("VS-1", png(1), cat);
        jdbc.sql("INSERT INTO b2b_redirect (id, from_path, to_path, created_at) VALUES (1, ?, '/a', UTC_TIMESTAMP(3))")
                .param("/product-" + ok.slug())
                .update();
        PublishRunView bad = assertFailsWithoutUpload(PublishFailCode.INVALID_SNAPSHOT);
        assertThat(bad.failDetail()).contains("shadow");
        jdbc.sql("DELETE FROM b2b_redirect").update();

        jdbc.sql("UPDATE b2b_listing_media SET object_key = 'product/2026/11/missing.png'")
                .update();
        assertThat(assertFailsWithoutUpload(PublishFailCode.MEDIA_UNAVAILABLE).failDetail())
                .isEqualTo("product/2026/11/missing.png");
        storage.put("product/2026/11/fake.png", "image/png", "GIF89a not a png at all".getBytes());
        jdbc.sql("UPDATE b2b_listing_media SET object_key = 'product/2026/11/fake.png'")
                .update();
        assertFailsWithoutUpload(PublishFailCode.MEDIA_INVALID);
        // 快照契约之外的内容（如被直接改库写坏的 slug）
        jdbc.sql("UPDATE b2b_listing_media SET object_key = ?")
                .param(ok.imageKey())
                .update();
        jdbc.sql("UPDATE b2b_listing SET slug = 'Bad Slug'").update();
        assertFailsWithoutUpload(PublishFailCode.INVALID_SNAPSHOT);
    }

    /** 从没发布过：首次导入、类目与知识库草稿都会触发自动发布，没有可发的内容时安静跳过；有了内容就照常发出。 */
    @Test
    void emptySiteThatWasNeverPublishedIsSkippedQuietly() {
        long cat = category("gifts");
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        PublishRunView r = publish.status().last();
        assertThat(r.trigger()).isEqualTo(PublishTrigger.AUTO);
        assertThat(r.status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertThat(r.failCode()).isEqualTo(PublishFailCode.EMPTY_LISTINGS);
        assertThat(dirty()).as("没发出去，标记留着").isEqualTo(1);
        assertThat(publishOnce()).as("同样的内容不反复").isFalse();
        kbArticle("draft-only", false);
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertAlerted(0);
        assertThat(keys()).isEmpty();
        listing("VS-1", png(1), cat);
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
    }

    /** 发布过的站点变空：站点仍显示旧内容，照旧算失败并告警。 */
    @Test
    void emptyCatalogAfterAPublishStillFailsAndAlerts() {
        Item a = listing("VS-1", png(1));
        goLive(publishNow());
        listings.unpublish(a.id(), listings.get(a.id()).version(), "SEASON_END", OP);
        PublishRunView r = publishNow();
        assertThat(r.status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(r.failCode()).isEqualTo(PublishFailCode.EMPTY_LISTINGS);
        assertAlerted(1);
    }

    // ---------------------------------------------------------------- 并发与恢复

    @Test
    void killedBuildingRunIsRecovered() {
        listing("VS-1", png(1));
        long id = publish.request(OP);
        at(id, "building_at", 5);
        assertThat(publishOnce()).as("构建中，不重复执行").isFalse();
        assertThat(run(id).status()).isEqualTo(PublishRunStatus.BUILDING);
        at(id, "building_at", 11);
        assertThat(publishOnce()).isFalse();
        PublishRunView r = run(id);
        assertThat(r.status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(r.failCode()).isEqualTo(PublishFailCode.INTERRUPTED);
        assertAlerted(1);
        assertThat(publishNow().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        // 排队的（还没开始）不算中断
        long queued = publish.request(OP);
        at(queued, "requested_at", 60);
        publishOnce();
        assertThat(run(queued).status()).isEqualTo(PublishRunStatus.SKIPPED);
    }

    /** 构建中被判中断：不能再更新 latest、不触发构建。 */
    @Test
    void recoveredRunCannotOverwriteLatest() {
        listing("VS-1", png(1));
        goLive(publishNow());
        String latest = object("latest.json");
        editTitle("VS-1", "Changed");
        long id = publish.request(OP);
        doAnswer(inv -> {
                    jdbc.sql("UPDATE b2b_publish_run SET status = 'FAILED', fail_reason = 'INTERRUPTED',"
                                    + " version = version + 1 WHERE id = ?")
                            .param(id)
                            .update();
                    return inv.callRealMethod();
                })
                .when(site)
                .put(startsWith("snapshots/"), any(), any());
        publishOnce();
        org.mockito.Mockito.reset(site);
        assertThat(object("latest.json")).isEqualTo(latest);
        assertThat(HOOKS).hasValue(1);
        assertThat(run(id).failCode()).isEqualTo(PublishFailCode.INTERRUPTED);
        assertThat(dirty()).isEqualTo(1);
    }

    @Test
    void doubleRequestOneRun() throws Exception {
        listing("VS-1", png(1));
        long id = publish.request(OP);
        assertThatThrownBy(() -> publish.request(OP)).satisfies(e -> assertCode(e, B2bError.B2B_PUBLISH_RUNNING));
        assertThatThrownBy(() -> publish.rollback("20261124T000000Z-00000000", OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_PUBLISH_RUNNING));
        // 到期的自动发布也不另起一条
        dueForAuto();
        publishOnce();
        assertThat(publish.runs(new PageQuery(1, 10)).total()).isEqualTo(1);
        assertThat(run(id).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(dirty()).as("合并进这一次").isZero();

        // 并发请求只建一条
        editTitle("VS-1", "Changed");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        int ok = 0;
        try {
            List<Future<Long>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                fs.add(pool.submit(() -> publish.request(OP)));
            }
            for (Future<Long> f : fs) {
                try {
                    f.get(30, TimeUnit.SECONDS);
                    ok++;
                } catch (java.util.concurrent.ExecutionException e) {
                    assertCode(e.getCause(), B2bError.B2B_PUBLISH_RUNNING);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(ok).isEqualTo(1);
        assertThat(publish.runs(new PageQuery(1, 10)).total()).isEqualTo(2);
    }

    /** 等待上线期间可以再发；新的出去后旧的记 SUPERSEDED，不告警。 */
    @Test
    void newerRunSupersedesWaitingOne() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        editTitle("VS-1", "Changed");
        PublishRunView second = publishNow();
        assertThat(second.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(run(first.id()).status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(run(first.id()).failCode()).isEqualTo(PublishFailCode.SUPERSEDED);
        assertAlerted(0);
        assertThat(HOOKS).hasValue(2);
        // 旧的构建晚到也不影响新的
        liveVersion = first.catalogVersion();
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(second.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(publish.status().current().id()).isEqualTo(second.id());
    }

    @Test
    void dirtyDebounced() {
        listing("VS-1", png(1)); // 建类目、发布内容都算修改
        editTitle("VS-1", "One");
        editTitle("VS-1", "Two");
        assertThat(dirty()).isEqualTo(1);
        assertThat(publishOnce()).as("最后一次修改不到 300 秒").isFalse();
        dueForAuto();
        // 构建读完之后、发布完成之前又有修改：这次修改没被读到，标记要留着
        doAnswer(inv -> {
                    editTitle("VS-1", "Late");
                    return inv.callRealMethod();
                })
                .when(site)
                .put(startsWith("snapshots/"), any(), any());
        assertThat(publishOnce()).isTrue();
        org.mockito.Mockito.reset(site);
        PublishRunView r = publish.status().last();
        assertThat(r.trigger()).isEqualTo(PublishTrigger.AUTO);
        assertThat(r.triggerBy()).isNull();
        assertThat(r.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + r.catalogVersion() + ".json"))
                .contains("Two")
                .doesNotContain("Late");
        assertThat(dirty()).isEqualTo(1);
        assertThat(HOOKS).hasValue(1);
        assertThat(publishOnce()).as("刚改过，继续等").isFalse();
        // 一直在改：最早一次修改起两个去抖时间也发
        jdbc.sql("UPDATE b2b_publish_request SET dirty_since = ?, updated_at = ? WHERE id = 1")
                .params(utc().minusSeconds(601), utc())
                .update();
        assertThat(publishOnce()).isTrue();
        assertThat(object("latest.json")).contains(publish.status().last().catalogVersion());
        assertThat(dirty()).isZero();
        assertThat(publishOnce()).isFalse();
        assertThat(HOOKS).hasValue(2);
    }

    /** 失败后不会每 30 秒重试一次：内容问题等下一次修改，其余隔 15 分钟。 */
    @Test
    void autoRetryBacksOff() {
        listing("VS-1", png(1));
        hookStatus = 503;
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        long first = exhaustHook(publish.status().last()).id();
        assertThat(publishOnce()).isFalse();
        at(first, "updated_at", 16);
        assertThat(publishOnce()).as("隔一段时间再试").isTrue();
        assertThat(HOOKS).hasValue(4);
        exhaustHook(publish.status().last());
        hookStatus = 200;
        // 内容问题：不重试
        at(publish.status().last().id(), "updated_at", 16);
        jdbc.sql("UPDATE b2b_listing SET slug = 'Bad Slug'").update();
        assertThat(publishOnce()).isTrue();
        assertThat(publish.status().last().failCode()).isEqualTo(PublishFailCode.INVALID_SNAPSHOT);
        at(publish.status().last().id(), "updated_at", 600);
        assertThat(publishOnce()).isFalse();
        // 又改了就再试
        jdbc.sql("UPDATE b2b_listing SET slug = 'good'").update();
        markDirty();
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
    }

    /** 读取过程中提交的修改不混进快照（REPEATABLE READ），之后会再发一次。 */
    @Test
    void consistentRead() {
        listing("VS-1", png(1));
        kbArticle("faq-1", true);
        // 跳转是最后读的一项；在它之前另一个事务改了商品并新增跳转，两者要么都看见要么都看不见
        doAnswer(inv -> {
                    Thread t = Thread.ofVirtual().start(() -> {
                        editTitle("VS-1", "Mid-read");
                        jdbc.sql("INSERT INTO b2b_redirect (id, from_path, to_path, created_at)"
                                        + " VALUES (9, '/mid-read', '/product-catalog', UTC_TIMESTAMP(3))")
                                .update();
                    });
                    t.join();
                    return inv.callRealMethod();
                })
                .when(redirects)
                .list();
        PublishRunView r = publishNow();
        org.mockito.Mockito.reset(redirects);
        assertThat(r.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + r.catalogVersion() + ".json"))
                .doesNotContain("Mid-read")
                .doesNotContain("mid-read");
        assertThat(dirty()).isEqualTo(1);
        dueForAuto();
        publishOnce();
        assertThat(object("snapshots/" + publish.status().last().catalogVersion() + ".json"))
                .contains("Mid-read")
                .contains("/mid-read");
    }

    @Test
    void blockedProductExcludedEvenIfStillPublished() {
        listing("VS-1", png(1));
        Item b = listing("VS-2", png(2));
        Item c = listing("VS-3", png(1));
        // 直接改库：封禁事件还没处理（或处理失败）时展示内容仍是已发布
        jdbc.sql("UPDATE product SET status = 'BLOCKED' WHERE id = ?")
                .param(b.productId())
                .update();
        jdbc.sql("UPDATE product SET status = 'RETIRED' WHERE id = ?")
                .param(c.productId())
                .update();
        assertThat(listings.get(b.id()).status().name()).isEqualTo("PUBLISHED");
        PublishRunView r = publishNow();
        assertThat(r.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + r.catalogVersion() + ".json"))
                .contains("VS-1")
                .contains("VS-3")
                .doesNotContain("VS-2");
        assertThat(keys()).noneMatch(k -> k.contains(Hashes.sha256Hex(png(2))));
    }

    // ---------------------------------------------------------------- 上线确认

    @Test
    void liveDetected() {
        listing("VS-1", png(1));
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(PROBES).as("没有等待上线的不发请求").hasValue(0);
        PublishRunView r = publishNow();
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        liveVersion = r.catalogVersion();
        B2bTestAccess.liveCheckOnce(ctx);
        PublishRunView live = run(r.id());
        assertThat(live.status()).isEqualTo(PublishRunStatus.LIVE);
        assertThat(live.liveAt()).isNotNull();
        PublishStatusView s = publish.status();
        assertThat(s.current()).isNull();
        assertThat(s.liveVersion()).isEqualTo(r.catalogVersion());
        assertThat(s.rolledBack()).isFalse();
        assertThat(s.enabled() && s.configured()).isTrue();
        assertAlerted(0);
    }

    /** 从进入等待上线算 15 分钟；先自动补触发一次构建，再超时才算失败；之后真上线了仍记 LIVE。 */
    @Test
    void notLiveIn15MinutesFailsAndWarns() {
        listing("VS-1", png(1));
        PublishRunView r = publishNow();
        // 构建花了很久不算在等待里
        at(r.id(), "building_at", 60);
        at(r.id(), "waiting_at", 14);
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(HOOKS).hasValue(1);
        expire(r.id());
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(r.id()).status()).as("先补触发一次").isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(HOOKS).hasValue(2);
        assertAlerted(0);
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(HOOKS).as("只补一次、重新计时").hasValue(2);
        expire(r.id());
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(run(r.id()).failCode()).isEqualTo(PublishFailCode.NOT_LIVE);
        assertAlerted(1);
        B2bTestAccess.liveCheckOnce(ctx);
        assertAlerted(1);
        assertThat(HOOKS).hasValue(2);
        // 晚到也算上线
        liveVersion = r.catalogVersion();
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.LIVE);
        assertThat(run(r.id()).failCode()).isNull();
        assertThat(publish.status().liveVersion()).isEqualTo(r.catalogVersion());
    }

    /** 已被更新的发布取代的，站点短暂显示它也不算上线。 */
    @Test
    void lateMatchOfAnOlderRunIsIgnored() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        expireTwice(first.id());
        editTitle("VS-1", "Changed");
        publishNow();
        liveVersion = first.catalogVersion();
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(first.id()).failCode()).isEqualTo(PublishFailCode.NOT_LIVE);
    }

    // ---------------------------------------------------------------- 回滚

    @Test
    void rollbackPointsLatestAndHooks() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        PublishRunView second = publishNow();
        goLive(second);
        // 回滚前积压的修改不会在回滚后自动发出去
        editTitle("VS-1", "Third");
        assertThat(dirty()).isEqualTo(1);

        assertThatThrownBy(() -> publish.rollback("20200101T000000Z-00000000", OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_NOT_FOUND));
        long id = publish.rollback(first.catalogVersion(), OP);
        publishOnce();
        PublishRunView r = run(id);
        assertThat(r.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(r.trigger()).isEqualTo(PublishTrigger.ROLLBACK);
        assertThat(r.catalogVersion()).isEqualTo(first.catalogVersion());
        assertThat(r.contentSha256()).isEqualTo(first.contentSha256());
        assertThat(object("latest.json"))
                .contains(first.catalogVersion())
                .contains(first.contentSha256())
                .contains(PREFIX + "snapshots/" + first.catalogVersion() + ".json");
        assertThat(HOOKS).hasValue(3);
        goLive(r);
        assertThat(dirty()).isZero();
        dueForAutoTimesOnly();
        assertThat(publishOnce()).as("不自动发出库里更新的内容").isFalse();
        assertThat(publish.status().rolledBack()).isTrue();
        assertThat(publish.status().liveVersion()).isEqualTo(first.catalogVersion());
        // 两条记录可以是同一个快照版本
        assertThat(run(first.id()).catalogVersion()).isEqualTo(r.catalogVersion());

        // 下一次修改：自动发出库里的最新内容
        editTitle("VS-1", "Fourth");
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        assertThat(object("snapshots/" + publish.status().last().catalogVersion() + ".json"))
                .contains("Fourth");
        assertThat(publish.status().rolledBack()).isFalse();
    }

    @Test
    void rollbackRefusesBlockedProductAndMissingSnapshot() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        String latest = object("latest.json");
        jdbc.sql("UPDATE product SET status = 'BLOCKED' WHERE id = ?")
                .param(a.productId())
                .update();
        long blocked = publish.rollback(first.catalogVersion(), OP);
        publishOnce();
        assertThat(run(blocked).failCode()).isEqualTo(PublishFailCode.ROLLBACK_BLOCKED_PRODUCT);
        jdbc.sql("UPDATE product SET status = 'ACTIVE' WHERE id = ?")
                .param(a.productId())
                .update();
        s3.deleteObject(d -> d.bucket(SITE_BUCKET).key(PREFIX + "snapshots/" + first.catalogVersion() + ".json"));
        long missing = publish.rollback(first.catalogVersion(), OP);
        publishOnce();
        assertThat(run(missing).failCode()).isEqualTo(PublishFailCode.SNAPSHOT_MISSING);
        assertThat(object("latest.json")).isEqualTo(latest);
        assertThat(HOOKS).hasValue(2);
        assertAlerted(2);
    }

    // ---------------------------------------------------------------- 回滚与自动发布（复审）

    /** 回滚被拒或失败不能挡住积压的自动发布（其中可能有召回下架）。 */
    @Test
    void refusedRollbackDoesNotSuppressAutoPublish() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-2", "Second");
        goLive(publishNow());
        jdbc.sql("UPDATE product SET status = 'BLOCKED' WHERE id = ?")
                .param(a.productId())
                .update();
        markDirty();
        long refused = publish.rollback(first.catalogVersion(), OP);
        publishOnce();
        assertThat(run(refused).failCode()).isEqualTo(PublishFailCode.ROLLBACK_BLOCKED_PRODUCT);
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        PublishRunView auto = publish.status().last();
        assertThat(auto.trigger()).isEqualTo(PublishTrigger.AUTO);
        assertThat(auto.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + auto.catalogVersion() + ".json")).doesNotContain("VS-1");
    }

    /** 回滚后站点上有、库里已下架的商品，其产品被封禁：强制发布（不等去抖、不因与回滚时内容相同而跳过）。 */
    @Test
    void blockedProductOnARolledBackSiteForcesAPublish() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        PublishRunView first = publishNow();
        goLive(first);
        listings.unpublish(a.id(), listings.get(a.id()).version(), "SEASON_END", OP);
        goLive(publishNow());
        PublishRunView back = rollbackNow(first.catalogVersion());
        goLive(back);
        assertThat(dirty()).isZero();
        assertThat(publish.status().rolledBack()).isTrue();

        catalog.blockProduct(a.productId(), "recall", OP);
        awaitForced();
        assertThat(publishOnce()).as("不等去抖").isTrue();
        PublishRunView auto = publish.status().last();
        assertThat(auto.trigger()).isEqualTo(PublishTrigger.AUTO);
        assertThat(auto.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + auto.catalogVersion() + ".json"))
                .contains("VS-2")
                .doesNotContain("VS-1");
        assertThat(dirty()).isZero();
        assertThat(publish.status().forced()).isFalse();
        assertThat(publish.status().rolledBack()).isFalse();
    }

    /** 产品已不再被任何展示内容引用，但线上快照里有它：也强制发布。 */
    @Test
    void blockedProductOnlyInThePublishedSnapshotForcesAPublish() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        goLive(publishNow());
        jdbc.sql("DELETE FROM b2b_listing_product WHERE listing_id = ?")
                .param(a.id())
                .update();
        catalog.blockProduct(a.productId(), "recall", OP);
        awaitForced();
        publishOnce();
        assertThat(object("snapshots/" + publish.status().last().catalogVersion() + ".json"))
                .doesNotContain("VS-1");
    }

    /** 与站点无关的产品封禁不触发发布。 */
    @Test
    void unrelatedBlockedProductDoesNotPublish() throws Exception {
        listing("VS-1", png(1));
        goLive(publishNow());
        long other = product(family());
        catalog.blockProduct(other, "recall", OP);
        Thread.sleep(2000);
        assertThat(dirty()).isZero();
    }

    /** 回滚按旧快照自己的产品核对，不看如今的关联；不清楚或查不到产品一律拒绝。 */
    @Test
    void rollbackChecksTheSnapshotsOwnProducts() {
        Item a = listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        // 商品改挂别的产品；公开内容没变：跳过，但产品并进线上快照
        long replacement = product(family());
        jdbc.sql("UPDATE b2b_listing_product SET product_id = ? WHERE listing_id = ?")
                .params(replacement, a.id())
                .update();
        assertThat(publishNow().status()).isEqualTo(PublishRunStatus.SKIPPED);
        editTitle2(a.id(), "Second");
        goLive(publishNow());
        for (long p : List.of(a.productId(), replacement)) {
            setStatus(p, "BLOCKED");
            assertThat(rollbackNow(first.catalogVersion()).failCode())
                    .isEqualTo(PublishFailCode.ROLLBACK_BLOCKED_PRODUCT);
            setStatus(p, "ACTIVE");
        }
        jdbc.sql("INSERT INTO b2b_publish_run_product (run_id, product_id, created_at)"
                        + " VALUES (?, 424242, UTC_TIMESTAMP(3))")
                .param(first.id())
                .update();
        assertThat(rollbackNow(first.catalogVersion()).failCode()).isEqualTo(PublishFailCode.ROLLBACK_PRODUCTS_UNKNOWN);
        jdbc.sql("DELETE FROM b2b_publish_run_product WHERE run_id = ?")
                .param(first.id())
                .update();
        assertThat(rollbackNow(first.catalogVersion()).failCode()).isEqualTo(PublishFailCode.ROLLBACK_PRODUCTS_UNKNOWN);
        assertThat(HOOKS).hasValue(2);
    }

    /** 读完内容之后、切换之前才封禁的产品：切换后再核对一次，强制再发。 */
    @Test
    void productBlockedWhileGoingLiveIsRepublished() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        duringLatestPut(() -> setStatus(a.productId(), "BLOCKED"));
        PublishRunView r = publishNow();
        org.mockito.Mockito.reset(site);
        assertThat(object("snapshots/" + r.catalogVersion() + ".json")).contains("VS-1");
        assertThat(publish.status().forced()).isTrue();
        assertThat(publishOnce()).isTrue();
        assertThat(object("snapshots/" + publish.status().last().catalogVersion() + ".json"))
                .doesNotContain("VS-1");
    }

    /** 强制发布失败：内容问题也隔一小段时间再试，不等下一次修改。 */
    @Test
    void forcedPublishOnlyWaitsForTheShortRetry() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        goLive(publishNow());
        jdbc.sql("UPDATE b2b_listing SET slug = 'Bad Slug' WHERE ref_no = 'VS-2'")
                .update();
        catalog.blockProduct(a.productId(), "recall", OP);
        awaitForced();
        assertThat(publishOnce()).isTrue();
        assertThat(publish.status().last().failCode()).isEqualTo(PublishFailCode.INVALID_SNAPSHOT);
        assertThat(publishOnce()).isFalse();
        jdbc.sql("UPDATE b2b_listing SET slug = 'good' WHERE ref_no = 'VS-2'").update();
        at(publish.status().last().id(), "updated_at", 6);
        assertThat(publishOnce()).isTrue();
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
    }

    /** 等待上线期间封禁：强制发布因内容相同跳过；那条最终没上线，站点上一版里有封禁产品，要再强制一次。 */
    @Test
    void forcedSkipWhileWaitingIsRedoneWhenTheWaitingRunNeverGoesLive() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        goLive(publishNow());
        listings.unpublish(a.id(), listings.get(a.id()).version(), "SEASON_END", OP);
        PublishRunView waiting = publishNow();
        catalog.blockProduct(a.productId(), "recall", OP);
        awaitForced();
        publishOnce();
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertThat(dirty()).isZero();
        expireTwice(waiting.id());
        assertThat(run(waiting.id()).failCode()).isEqualTo(PublishFailCode.NOT_LIVE);
        assertThat(publish.status().forced()).isTrue();
        assertThat(publishOnce()).isTrue();
        PublishRunView again = publish.status().last();
        assertThat(again.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + again.catalogVersion() + ".json")).doesNotContain("VS-1");
    }

    /** 钩子失败：同一条记录再试，不从库里重建；回滚切换之后不会被自动撤销。 */
    @Test
    void rollbackSurvivesHookFailure() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        editTitle("VS-1", "Third");
        hookStatus = 500;
        PublishRunView r = rollbackNow(first.catalogVersion());
        assertThat(r.status()).isEqualTo(PublishRunStatus.BUILDING);
        assertThat(object("latest.json")).contains(first.catalogVersion());
        assertThat(dirty()).as("切换了就算数").isZero();
        assertThat(publishOnce()).as("没到重试时间").isFalse();
        assertThatThrownBy(() -> publish.request(OP)).satisfies(e -> assertCode(e, B2bError.B2B_PUBLISH_RUNNING));
        hookStatus = 200;
        hookDue(r.id());
        assertThat(publishOnce()).isTrue();
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertAlerted(0);

        hookStatus = 500;
        PublishRunView again = exhaustHook(rollbackNow(first.catalogVersion()));
        assertThat(again.failCode()).isEqualTo(PublishFailCode.HOOK_FAILED);
        assertAlerted(1);
        dueForAutoTimesOnly();
        assertThat(publishOnce()).as("不自动撤销").isFalse();
        assertThat(object("latest.json")).contains(first.catalogVersion());
        assertThat(publish.status().rolledBack()).isTrue();
    }

    /** 普通发布的钩子失败也是同一条记录再试，不重建、不重传。 */
    @Test
    void publishRetriesTheHookOfTheSameRun() {
        listing("VS-1", png(1));
        hookStatus = 503;
        PublishRunView r = publishNow();
        assertThat(r.status()).isEqualTo(PublishRunStatus.BUILDING);
        editTitle("VS-1", "Later");
        hookStatus = 200;
        hookDue(r.id());
        assertThat(publishOnce()).isTrue();
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + run(r.id()).catalogVersion() + ".json"))
                .doesNotContain("Later");
        assertThat(dirty()).as("期间的修改留着").isEqualTo(1);
        assertThat(publish.runs(new PageQuery(1, 10)).total()).isEqualTo(1);
    }

    /** 写完 latest.json 就崩溃：恢复时去桶里核对，接着触发构建；没写成的才算失败。 */
    @Test
    void crashAfterLatestIsResumedNotUndone() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        editTitle("VS-1", "Third");
        long id = publish.rollback(first.catalogVersion(), OP);
        doAnswer(inv -> {
                    inv.callRealMethod();
                    throw new AssertionError("crash");
                })
                .when(site)
                .put(eq("latest.json"), any(), any());
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(site);
        assertThat(run(id).status()).isEqualTo(PublishRunStatus.BUILDING);
        at(id, "building_at", 11);
        assertThat(publishOnce()).isTrue();
        assertThat(run(id).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(HOOKS).hasValue(3);
        assertThat(dirty()).isZero();
        assertAlerted(0);

        // 没写成就崩溃：算中断
        goLive(run(id));
        editTitle("VS-1", "Fourth");
        long next = publish.request(OP);
        doThrow(new AssertionError("crash")).when(site).put(eq("latest.json"), any(), any());
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(site);
        at(next, "building_at", 11);
        publishOnce();
        assertThat(run(next).failCode()).isEqualTo(PublishFailCode.INTERRUPTED);
    }

    /** 写 latest.json 报错不等于没写上：核对后按实际结果走；核对不了就留着等恢复。 */
    @Test
    void ambiguousLatestWriteIsVerified() {
        listing("VS-1", png(1));
        failLatestPut(true);
        assertThat(publishNow().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        org.mockito.Mockito.reset(site);
        editTitle("VS-1", "Second");
        failLatestPut(false);
        assertThat(publishNow().failCode()).isEqualTo(PublishFailCode.STORAGE_FAILED);
        org.mockito.Mockito.reset(site);
        assertAlerted(1);

        failLatestPut(true);
        // 第一次读是构建前，之后的核对读不到
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(inv -> {
                    if (reads.getAndIncrement() == 0) {
                        return inv.callRealMethod();
                    }
                    throw new SiteStorageException("get S3Exception 503");
                })
                .when(site)
                .get("latest.json");
        PublishRunView unknown = publishNow();
        assertThat(unknown.status()).isEqualTo(PublishRunStatus.BUILDING);
        assertAlerted(2);
        at(unknown.id(), "building_at", 11);
        assertThat(publishOnce()).as("还是核对不了").isFalse();
        assertThat(run(unknown.id()).status()).isEqualTo(PublishRunStatus.BUILDING);
        org.mockito.Mockito.reset(site);
        assertThat(publishOnce()).isTrue();
        assertThat(run(unknown.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
    }

    /** 站点停在回滚版本期间，不上站的修改（知识库草稿、停用的类目）不会把回滚掉的内容发出去。 */
    @Test
    void nonPublicEditsKeepTheRollback() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        goLive(rollbackNow(first.catalogVersion()));
        String latest = object("latest.json");

        kbArticle("draft-only", false);
        long cat = category("spare");
        categories.setEnabled(cat, 0, false, OP);
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertThat(object("latest.json")).isEqualTo(latest);
        assertThat(dirty()).isZero();
        assertThat(publish.status().rolledBack()).isTrue();
        // 手动发布照发（人明确要发）
        PublishRunView manual = publishNow();
        assertThat(manual.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + manual.catalogVersion() + ".json")).contains("Second");
    }

    /** 认领时就记下变更计数：中断、存储失败之后又有修改，不受失败退避影响。 */
    @Test
    void editsAfterClaimEscapeTheBackoff() {
        listing("VS-1", png(1));
        dueForAuto();
        doThrow(new AssertionError("crash")).when(redirects).list();
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(redirects);
        long id = publish.status().last().id();
        editTitle("VS-1", "Edited while down");
        dueForAuto();
        at(id, "building_at", 11);
        assertThat(publishOnce()).isTrue();
        assertThat(run(id).failCode()).isEqualTo(PublishFailCode.INTERRUPTED);
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        // 没有新修改的中断仍隔一段时间
        editTitle("VS-1", "Again");
        dueForAuto();
        doThrow(new AssertionError("crash")).when(redirects).list();
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(redirects);
        at(publish.status().last().id(), "building_at", 11);
        assertThat(publishOnce()).isFalse();
    }

    /** 内容没变的发布不再重新下载图片。 */
    @Test
    void unchangedImagesAreNotDownloadedAgain() {
        listing("VS-1", png(1));
        publishNow();
        assertThat(publishNow().status()).isEqualTo(PublishRunStatus.SKIPPED);
        org.mockito.Mockito.clearInvocations(storage);
        assertThat(publishNow().status()).isEqualTo(PublishRunStatus.SKIPPED);
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.never())
                .get(any(), org.mockito.ArgumentMatchers.anyLong());
    }

    /** 强制发布没成、回滚清了标记而它自己的钩子也放弃：站点上还有封禁产品，要重新强制。 */
    @Test
    void forcedPublishSurvivesARollbackWhoseHookGivesUp() {
        Recall r = recallOnLiveSite();
        hookStatus = 500;
        assertThat(publishOnce()).isTrue();
        assertThat(exhaustHook(publish.status().last()).failCode()).isEqualTo(PublishFailCode.HOOK_FAILED);
        assertThat(publish.status().forced()).isTrue();
        exhaustHook(rollbackNow(r.clean().catalogVersion()));
        assertForcedAndRepublished();
    }

    /** 同上，强制发布已在等待上线、被回滚取代。 */
    @Test
    void forcedPublishSupersededByARollbackWhoseHookGivesUp() {
        Recall r = recallOnLiveSite();
        assertThat(publishOnce()).isTrue();
        PublishRunView forced = publish.status().last();
        assertThat(forced.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(publish.status().forced()).isFalse();
        hookStatus = 500;
        PublishRunView back = rollbackNow(r.clean().catalogVersion());
        assertThat(run(forced.id()).failCode()).isEqualTo(PublishFailCode.SUPERSEDED);
        exhaustHook(back);
        assertForcedAndRepublished();
    }

    /** 切换之后任何失败都一样（这里是内部错误）。 */
    @Test
    void internalErrorAfterTheSwitchRestoresTheForce() {
        Recall r = recallOnLiveSite();
        assertThat(publishOnce()).isTrue();
        doThrow(new IllegalStateException("boom")).when(deploy).trigger(any());
        PublishRunView back = rollbackNow(r.clean().catalogVersion());
        org.mockito.Mockito.reset(deploy);
        assertThat(back.failCode()).isEqualTo(PublishFailCode.INTERNAL_ERROR);
        assertForcedAndRepublished();
    }

    /** 切换后放弃而站点上没有封禁产品：不强制，回滚照旧保持。 */
    @Test
    void giveUpWithoutABlockedProductDoesNotForce() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        hookStatus = 500;
        exhaustHook(rollbackNow(first.catalogVersion()));
        assertThat(publish.status().forced()).isFalse();
        assertThat(dirty()).isZero();
    }

    /** 强制发布一直失败不会自己加快重试（每次失败不再加计数）。 */
    @Test
    void repeatedForcedFailuresKeepTheShortRetry() {
        recallOnLiveSite();
        hookStatus = 500;
        assertThat(publishOnce()).isTrue();
        exhaustHook(publish.status().last());
        assertThat(publish.status().forced()).isTrue();
        assertThat(publishOnce()).as("隔 5 分钟").isFalse();
    }

    /** 还没确认上线就被取代的发布也可能正显示在站点上：里面的产品封禁一样强制。 */
    @Test
    void productInASupersededRunMayStillBeOnTheSite() {
        listing("VS-2", png(2));
        goLive(publishNow());
        Item a = listing("VS-1", png(1));
        publishNow();
        listings.unpublish(a.id(), listings.get(a.id()).version(), "SEASON_END", OP);
        publishNow();
        catalog.blockProduct(a.productId(), "recall", OP);
        awaitForced();
    }

    /** 从没上过站的草稿引用的产品封禁：不撤销回滚。 */
    @Test
    void blockedDraftProductDoesNotUndoARollback() throws Exception {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        goLive(rollbackNow(first.catalogVersion()));
        long family = family();
        long drafted = product(family);
        listings.save(new SaveListingCommand(
                null,
                null,
                family,
                List.of(drafted),
                "VS-D",
                "l-" + uid(),
                anyCategory(),
                1,
                content("Draft"),
                List.of(new MediaItem("product/2026/11/draft.png", bi("Pin", "徽章"))),
                OP));
        assertThat(dirty()).isZero();
        catalog.blockProduct(drafted, "recall", OP);
        Thread.sleep(2500);
        assertThat(dirty()).isZero();
        assertThat(publish.status().rolledBack()).isTrue();
    }

    /** 还没上站的已发布商品：下架并普通标记，不算强制。 */
    @Test
    void blockedProductNotOnTheSiteIsAPlainEdit() {
        listing("VS-1", png(1));
        goLive(publishNow());
        Item pending = listing("VS-2", png(2));
        clearDirty();
        catalog.blockProduct(pending.productId(), "recall", OP);
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .until(() -> dirty() == 1);
        assertThat(publish.status().forced()).isFalse();
    }

    /** 线上快照涉及哪些产品不清楚：有展示内容引用就强制（哪怕已下架），没有引用的不管。 */
    @Test
    void unknownProductSetIsTreatedAsOnTheSite() throws Exception {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        goLive(publishNow());
        listings.unpublish(a.id(), listings.get(a.id()).version(), "SEASON_END", OP);
        clearDirty();
        jdbc.sql("DELETE FROM b2b_publish_run_product").update();
        catalog.blockProduct(product(family()), "recall", OP);
        Thread.sleep(2000);
        assertThat(dirty()).isZero();
        catalog.blockProduct(a.productId(), "recall", OP);
        awaitForced();
    }

    /** 失败时线上的产品集不清楚：看曾发布过的展示内容引用的产品里有没有封禁的。 */
    @Test
    void unknownProductSetFallsBackToEverPublishedListings() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        goLive(publishNow());
        listings.unpublish(a.id(), listings.get(a.id()).version(), "SEASON_END", OP);
        PublishRunView waiting = publishNow();
        jdbc.sql("DELETE FROM b2b_publish_run_product").update();
        setStatus(a.productId(), "BLOCKED");
        expireTwice(waiting.id());
        assertThat(run(waiting.id()).failCode()).isEqualTo(PublishFailCode.NOT_LIVE);
        assertThat(publish.status().forced()).isTrue();
    }

    /** 记 NOT_LIVE 与重新强制同一事务：强制没记上，状态也不变，下一轮再来。 */
    @Test
    void notLiveAndForceAreAtomic() {
        Recall r = recallOnLiveSite();
        assertThat(publishOnce()).isTrue();
        PublishRunView waiting = publish.status().last();
        expire(waiting.id());
        B2bTestAccess.liveCheckOnce(ctx);
        expire(waiting.id());
        doThrow(new AssertionError("crash")).when(requests).markForced(any(), any());
        assertThatThrownBy(() -> B2bTestAccess.liveCheckOnce(ctx)).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(requests);
        assertThat(run(waiting.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(waiting.id()).failCode()).isEqualTo(PublishFailCode.NOT_LIVE);
        assertThat(publish.status().forced()).isTrue();
        assertThat(r.clean().catalogVersion()).isNotNull();
    }

    /** 切换后的核对在触发构建之前：钩子那一步崩溃也不会漏。 */
    @Test
    void recheckHappensBeforeTheHook() {
        Item a = listing("VS-1", png(1));
        listing("VS-2", png(2));
        duringLatestPut(() -> setStatus(a.productId(), "BLOCKED"));
        doThrow(new AssertionError("crash")).when(deploy).trigger(any());
        long id = publish.request(OP);
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(site, deploy);
        assertThat(publish.status().forced()).isTrue();
        // 接着触发构建；强制标记不被这次的收尾清掉
        hookDue(id);
        publishOnce();
        assertThat(run(id).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(publish.status().forced()).isTrue();
        assertThat(publishOnce()).isTrue();
        assertThat(object("snapshots/" + publish.status().last().catalogVersion() + ".json"))
                .doesNotContain("VS-1");
    }

    /** 算不出库里内容的哈希不影响回滚；下一次自动发布补算并跳过。 */
    @Test
    void rollbackDoesNotDependOnTheDatabaseHash() {
        Item a = listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        String good = jdbc.sql("SELECT content FROM b2b_listing WHERE id = ?")
                .param(a.id())
                .query(String.class)
                .single();
        jdbc.sql("UPDATE b2b_listing SET content = '[1]' WHERE id = ?")
                .param(a.id())
                .update();
        PublishRunView back = rollbackNow(first.catalogVersion());
        assertThat(back.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        goLive(back);
        jdbc.sql("UPDATE b2b_listing SET content = ? WHERE id = ?")
                .params(good, a.id())
                .update();
        String latest = object("latest.json");
        kbArticle("draft-only", false);
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertThat(object("latest.json")).isEqualTo(latest);
        editTitle("VS-1", "Third");
        dueForAuto();
        publishOnce();
        assertThat(publish.status().last().status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
    }

    /** 回滚时库里的内容发不出去（空目录、缺图、坏图）：之后修好了就是修改，自动发布照发。 */
    @Test
    void contentFixedAfterARollbackIsPublished() {
        Item a = listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());

        listings.unpublish(a.id(), listings.get(a.id()).version(), "MISTAKE", OP);
        goLive(rollbackNow(first.catalogVersion()));
        listings.publish(a.id(), listings.get(a.id()).version(), OP);
        assertAutoPublishes("Second");
        goLive(publish.status().last());

        String good = a.imageKey();
        storage.put("product/2026/11/bad-" + a.slug() + ".png", "image/png", "GIF89a not a png at all".getBytes());
        for (String bad : List.of("product/2026/11/missing-3.png", "product/2026/11/bad-" + a.slug() + ".png")) {
            jdbc.sql("UPDATE b2b_listing_media SET object_key = ?").param(bad).update();
            goLive(rollbackNow(first.catalogVersion()));
            jdbc.sql("UPDATE b2b_listing_media SET object_key = ?").param(good).update();
            markDirty();
            assertAutoPublishes("Second");
            goLive(publish.status().last());
        }
    }

    /** 切换之后、记哈希之前崩溃：恢复时补算，之后的修改照发。 */
    @Test
    void crashBeforeTheHashIsStoredIsFilledOnResume() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        long id = publish.rollback(first.catalogVersion(), OP);
        doThrow(new AssertionError("crash")).when(deploy).trigger(any());
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(deploy);
        hookDue(id);
        assertThat(publishOnce()).isTrue();
        goLive(run(id));
        // 第一次修改就要照发（不能先拿一次自动发布去补基准）
        editTitle("VS-1", "Third");
        assertAutoPublishes("Third");
    }

    /** 硬崩溃后 11 分钟才恢复、图片缓存也没了（换了进程）：补哈希有自己的时限，不被构建的 8 分钟挡住。 */
    @Test
    void hashIsFilledEvenWhenTheBuildLimitHasPassed() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        long id = publish.rollback(first.catalogVersion(), OP);
        doThrow(new AssertionError("crash")).when(deploy).trigger(any());
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(deploy);
        // 连 latest_at 都没来得及记
        jdbc.sql("UPDATE b2b_publish_run SET latest_at = NULL, next_hook_at = NULL WHERE id = ?")
                .param(id)
                .update();
        at(id, "building_at", 11);
        forgetMedia();
        assertThat(publishOnce()).isTrue();
        assertThat(dbSha256(id)).isNotNull();
        goLive(run(id));
        editTitle("VS-1", "Third");
        assertAutoPublishes("Third");
    }

    /** 恢复时触发构建又出错：同样先记失败并告警，再补哈希。 */
    @Test
    void resumeAlertsBeforeTheHashIsFilled() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        long id = publish.rollback(first.catalogVersion(), OP);
        doThrow(new AssertionError("crash")).when(deploy).trigger(any());
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        hookDue(id);
        forgetMedia();
        List<Integer> alertsWhenReadingImages = new ArrayList<>();
        doAnswer(inv -> {
                    alertsWhenReadingImages.add(alerts());
                    return inv.callRealMethod();
                })
                .when(storage)
                .get(any(), org.mockito.ArgumentMatchers.anyLong());
        doThrow(new IllegalStateException("boom")).when(deploy).trigger(any());
        assertThat(publishOnce()).isTrue();
        org.mockito.Mockito.reset(deploy, storage);
        assertThat(run(id).failCode()).isEqualTo(PublishFailCode.INTERNAL_ERROR);
        assertThat(alertsWhenReadingImages).isNotEmpty().containsOnly(1);
        assertThat(dbSha256(id)).isNotNull();
    }

    /** 触发构建那一步抛异常：先记失败并告警，再算哈希（冷缓存要下载全部图片，不能拖着告警）。 */
    @Test
    void failureIsAlertedBeforeTheHashIsComputed() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        forgetMedia();
        List<Integer> alertsWhenReadingImages = new ArrayList<>();
        doAnswer(inv -> {
                    alertsWhenReadingImages.add(alerts());
                    return inv.callRealMethod();
                })
                .when(storage)
                .get(any(), org.mockito.ArgumentMatchers.anyLong());
        doThrow(new IllegalStateException("boom")).when(deploy).trigger(any());
        PublishRunView r = rollbackNow(first.catalogVersion());
        org.mockito.Mockito.reset(deploy, storage);
        assertThat(r.failCode()).isEqualTo(PublishFailCode.INTERNAL_ERROR);
        assertThat(alertsWhenReadingImages).isNotEmpty().containsOnly(1);
        assertThat(dbSha256(r.id())).isNotNull();
    }

    /** 回滚时没记下哈希，但库里现在的内容与站点停着的快照相同：就是没有修改，按“内容没变”跳过，不报“分不清”。 */
    @Test
    void contentEqualToTheRolledBackSnapshotIsNotUnknown() {
        Item a = listing("VS-1", png(1));
        String original = jdbc.sql("SELECT content FROM b2b_listing WHERE id = ?")
                .param(a.id())
                .query(String.class)
                .single();
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        jdbc.sql("UPDATE b2b_listing SET content = '[1]' WHERE id = ?")
                .param(a.id())
                .update();
        PublishRunView back = rollbackNow(first.catalogVersion());
        goLive(back);
        assertThat(dbSha256(back.id())).isNull();
        jdbc.sql("UPDATE b2b_listing SET content = ? WHERE id = ?")
                .params(original, a.id())
                .update();
        markDirty();
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        PublishRunView skipped = publish.status().last();
        assertThat(skipped.status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertThat(skipped.failCode()).isNull();
        assertThat(dirty()).isZero();
        assertAlerted(0);
        // 之后的修改就是修改
        editTitle("VS-1", "Third");
        assertAutoPublishes("Third");
        assertAlerted(0);
    }

    /** 触发构建那一步抛异常：哈希照记，之后的修改照发。 */
    @Test
    void hookExceptionStillStoresTheHash() {
        listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        doThrow(new IllegalStateException("boom")).when(deploy).trigger(any());
        assertThat(rollbackNow(first.catalogVersion()).failCode()).isEqualTo(PublishFailCode.INTERNAL_ERROR);
        org.mockito.Mockito.reset(deploy);
        editTitle("VS-1", "Third");
        assertAutoPublishes("Third");
    }

    /** 哈希一直没有：保持回滚，但不悄悄吞掉修改——待发布标记留着、告警一次、状态里看得见，人工可以发。 */
    @Test
    void unknownHashKeepsTheRollbackVisibly() {
        Item a = listing("VS-1", png(1));
        PublishRunView first = publishNow();
        goLive(first);
        editTitle("VS-1", "Second");
        goLive(publishNow());
        jdbc.sql("UPDATE b2b_listing SET content = '[1]' WHERE id = ?")
                .param(a.id())
                .update();
        goLive(rollbackNow(first.catalogVersion()));
        String good = "{\"title\":{\"en\":\"Edited\",\"zh\":\"改\"},\"specs\":[]}";
        jdbc.sql("UPDATE b2b_listing SET content = ? WHERE id = ?")
                .params(good, a.id())
                .update();
        markDirty();
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        PublishRunView skipped = publish.status().last();
        assertThat(skipped.status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertThat(String.valueOf(skipped.failCode())).isEqualTo("ROLLED_BACK_HASH_UNKNOWN");
        assertThat(dirty()).as("修改没发出去，标记留着").isEqualTo(1);
        assertAlerted(1);
        assertThat(publish.status().toString()).contains("rolledBackHashUnknown=true");
        assertThat(publishOnce()).as("同样的内容不反复").isFalse();
        kbArticle("draft-only", false);
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        assertThat(dirty()).isEqualTo(1);
        assertAlerted(1);
        // 人工发布
        PublishRunView manual = publishNow();
        assertThat(manual.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + manual.catalogVersion() + ".json")).contains("Edited");
        assertThat(dirty()).isZero();
        assertThat(publish.status().toString()).contains("rolledBackHashUnknown=false");
    }

    /** 切换后核对产品时数据库一时出错：不触发构建也不算失败，留着下一轮再核对、再触发。 */
    @Test
    void transientErrorInRecheckIsRetried() {
        listing("VS-1", png(1));
        doThrow(new org.springframework.dao.QueryTimeoutException("slow"))
                .when(runRepo)
                .productsOfRun(org.mockito.ArgumentMatchers.anyLong());
        PublishRunView r = publishNow();
        assertThat(r.status()).isEqualTo(PublishRunStatus.BUILDING);
        assertThat(HOOKS).hasValue(0);
        assertAlerted(0);
        org.mockito.Mockito.reset(runRepo);
        hookDue(r.id());
        assertThat(publishOnce()).isTrue();
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(HOOKS).hasValue(1);
    }

    @Test
    void rollbackVersionMustLookLikeOne() {
        for (String v : new String[] {null, "", "latest", "../x", "20261124T000000Z-XYZ00000"}) {
            assertThatThrownBy(() -> publish.rollback(v, OP))
                    .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("COMMON_INVALID_ARGUMENT"));
        }
    }

    // ---------------------------------------------------------------- 开关与保密

    @Test
    void flagOffRejects() {
        listing("VS-1", png(1));
        long queued = publish.request(OP);
        flag(false);
        assertThatThrownBy(() -> publish.request(OP)).satisfies(e -> assertCode(e, B2bError.B2B_PUBLISH_DISABLED));
        assertThatThrownBy(() -> publish.rollback("20261124T000000Z-00000000", OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_PUBLISH_DISABLED));
        assertThat(publish.status().enabled()).isFalse();
        // 排队的取消，到期的自动发布也不跑
        dueForAuto();
        assertThat(publishOnce()).isFalse();
        assertThat(run(queued).failCode()).isEqualTo(PublishFailCode.DISABLED);
        assertThat(publishOnce()).isFalse();
        assertThat(keys()).isEmpty();
        assertThat(HOOKS).hasValue(0);
        assertAlerted(0);
        flag(true);
        assertThat(publishOnce()).as("打开后自动发布继续").isTrue();
    }

    /** 召回等着强制发布而发布不可用（开关关了 / 配置没了）：站点仍显示封禁的产品，告警（限频 10 分钟），不丢强制标记。 */
    @Test
    void forcedPublishWhileUnavailableAlerts() {
        recallOnLiveSite();
        flag(false);
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).hasSize(1);
        assertThat(unavailableAlerts().getFirst()).contains("forced").contains("disabled");
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).as("10 分钟内不重复").hasSize(1);
        B2bTestAccess.unavailableAlertedAgo(ctx, 11);
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).hasSize(2);
        assertAlerted(0);
        assertThat(publish.status().forced()).isTrue();
        flag(true);
        assertForcedAndRepublished();
    }

    @Test
    void forcedPublishWhileUnconfiguredAlerts() {
        recallOnLiveSite();
        org.mockito.Mockito.doReturn(false).when(deploy).configured(any());
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).hasSize(1);
        assertThat(unavailableAlerts().getFirst()).contains("not-configured").doesNotContain("deploy_hooks");
        org.mockito.Mockito.reset(deploy);
        assertForcedAndRepublished();
    }

    /** latest.json 已切换、还没触发构建成功时发布被关：记录卡住、手动发布一直报“在进行中”，告警。 */
    @Test
    void switchedRunStuckWhileUnavailableAlerts() {
        listing("VS-1", png(1));
        hookStatus = 500;
        PublishRunView r = publishNow();
        assertThat(r.status()).isEqualTo(PublishRunStatus.BUILDING);
        flag(false);
        hookDue(r.id());
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).hasSize(1);
        assertThat(unavailableAlerts().getFirst()).contains("run=" + r.id());
    }

    /** 写 latest.json 那一步中断、又没法去桶里核对：可能已经切换，同样告警。 */
    @Test
    void possiblySwitchedRunStuckWhileUnavailableAlerts() {
        listing("VS-1", png(1));
        long id = publish.request(OP);
        duringLatestPut(() -> {
            throw new AssertionError("crash");
        });
        assertThatThrownBy(this::publishOnce).isInstanceOf(AssertionError.class);
        org.mockito.Mockito.reset(site);
        flag(false);
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).as("可能还在构建").isEmpty();
        at(id, "building_at", 11);
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).hasSize(1);
    }

    /** 从没发布过的站点、没有召回的普通积压：关着就关着，不告警。 */
    @Test
    void unavailableWithoutRecallOrNeverPublishedDoesNotAlert() {
        listing("VS-1", png(1));
        jdbc.sql("UPDATE b2b_publish_request SET force_reason = 'PRODUCT_BLOCKED' WHERE id = 1")
                .update();
        flag(false);
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).as("从没发布过").isEmpty();
        clearDirty();
        flag(true);
        goLive(publishNow());
        editTitle("VS-1", "Changed");
        dueForAuto();
        flag(false);
        assertThat(publishOnce()).isFalse();
        assertThat(unavailableAlerts()).as("普通积压").isEmpty();
    }

    /** 站点被回退到别的部署（控制台操作、前缀配错、旧构建晚完成）：告警一次，不改状态、不触发构建。 */
    @Test
    void driftIsAlertedOnceWithoutChangingState() {
        listing("VS-1", png(1));
        PublishRunView r = publishNow();
        goLive(r);
        at(r.id(), "updated_at", 11);
        B2bTestAccess.driftCheckDue(ctx);
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(drifts()).isEmpty();
        liveVersion = "20260101T000000Z-00000000";
        for (int i = 0; i < 2; i++) {
            B2bTestAccess.driftCheckDue(ctx);
            B2bTestAccess.liveCheckOnce(ctx);
        }
        assertThat(drifts()).hasSize(1);
        assertThat(drifts().getFirst()).contains(r.catalogVersion());
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.LIVE);
        assertThat(HOOKS).hasValue(1);
        assertAlerted(0);
    }

    @Test
    void hookUrlAndKeysNeverInDatabaseOrLogs() {
        listing("VS-1", png(1));
        hookStatus = 404;
        exhaustHook(publishNow());
        List<String> rows = jdbc.sql("SELECT CONCAT_WS('|', catalog_version, snapshot_version, reason, fail_reason)"
                        + " FROM b2b_publish_run")
                .query(String.class)
                .list();
        String all = rows + " "
                + appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList()
                + publish.runs(new PageQuery(1, 10)) + publish.status();
        assertThat(all)
                .contains("HOOK_FAILED")
                .doesNotContain("it-very-secret")
                .doesNotContain("deploy_hooks")
                .doesNotContain(SharedContainers.MINIO_PASSWORD);
    }

    // ---------------------------------------------------------------- 辅助

    /** @param clean 不含封禁产品、曾上线的快照 */
    record Recall(PublishRunView clean, Item blocked) {}

    /** 站点上显示着 VS-1，它的产品刚被封禁（强制发布待执行）；之前有一版不含它。 */
    Recall recallOnLiveSite() {
        listing("VS-2", png(2));
        PublishRunView clean = publishNow();
        goLive(clean);
        Item a = listing("VS-1", png(1));
        goLive(publishNow());
        catalog.blockProduct(a.productId(), "recall", OP);
        awaitForced();
        return new Recall(clean, a);
    }

    void assertAutoPublishes(String text) {
        dueForAuto();
        assertThat(publishOnce()).isTrue();
        PublishRunView r = publish.status().last();
        assertThat(r.trigger()).isEqualTo(PublishTrigger.AUTO);
        assertThat(r.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + r.catalogVersion() + ".json")).contains(text);
    }

    void assertForcedAndRepublished() {
        assertThat(publish.status().forced()).isTrue();
        hookStatus = 200;
        assertThat(publishOnce()).isTrue();
        PublishRunView r = publish.status().last();
        assertThat(r.trigger()).isEqualTo(PublishTrigger.AUTO);
        assertThat(r.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(object("snapshots/" + r.catalogVersion() + ".json"))
                .contains("VS-2")
                .doesNotContain("VS-1");
        assertThat(object("latest.json")).contains(r.catalogVersion());
    }

    record Item(long id, long productId, String slug, String imageKey) {}

    boolean publishOnce() {
        return B2bTestAccess.publishOnce(ctx);
    }

    PublishRunView publishNow() {
        long id = publish.request(OP);
        publishOnce();
        return run(id);
    }

    PublishRunView rollbackNow(String version) {
        long id = publish.rollback(version, OP);
        publishOnce();
        return run(id);
    }

    void hookDue(long runId) {
        jdbc.sql("UPDATE b2b_publish_run SET next_hook_at = ? WHERE id = ?")
                .params(utc().minusSeconds(1), runId)
                .update();
    }

    /** 第一次已失败，再推进到放弃。 */
    PublishRunView exhaustHook(PublishRunView r) {
        for (int i = 0; i < 2; i++) {
            assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.BUILDING);
            hookDue(r.id());
            publishOnce();
        }
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.FAILED);
        return run(r.id());
    }

    /** 第一次到时限补触发构建，第二次才算失败。 */
    void expireTwice(long runId) {
        for (int i = 0; i < 2; i++) {
            expire(runId);
            B2bTestAccess.liveCheckOnce(ctx);
        }
    }

    void awaitForced() {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .until(() -> publish.status().forced());
    }

    void duringLatestPut(Runnable work) {
        doAnswer(inv -> {
                    work.run();
                    return inv.callRealMethod();
                })
                .when(site)
                .put(eq("latest.json"), any(), any());
    }

    void failLatestPut(boolean written) {
        doAnswer(inv -> {
                    if (written) {
                        inv.callRealMethod();
                    }
                    throw new SiteStorageException("put ApiCallTimeoutException");
                })
                .when(site)
                .put(eq("latest.json"), any(), any());
    }

    void setStatus(long productId, String status) {
        jdbc.sql("UPDATE product SET status = ? WHERE id = ?")
                .params(status, productId)
                .update();
    }

    void goLive(PublishRunView r) {
        liveVersion = r.catalogVersion();
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.LIVE);
    }

    PublishRunView run(long id) {
        return publish.runs(new PageQuery(1, 100)).items().stream()
                .filter(r -> r.id() == id)
                .findFirst()
                .orElseThrow();
    }

    PublishRunView assertFailsWithoutUpload(PublishFailCode code) {
        int alerts = alerts();
        PublishRunView r = publishNow();
        assertThat(r.status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(r.failCode()).isEqualTo(code);
        assertThat(keys()).isEmpty();
        assertThat(HOOKS).hasValue(0);
        assertThat(alerts()).isEqualTo(alerts + 1);
        return r;
    }

    PublishRunView assertSkippedWithoutUpload(PublishFailCode code) {
        int alerts = alerts();
        PublishRunView r = publishNow();
        assertThat(r.status()).isEqualTo(PublishRunStatus.SKIPPED);
        assertThat(r.failCode()).isEqualTo(code);
        assertThat(keys()).isEmpty();
        assertThat(HOOKS).hasValue(0);
        assertThat(alerts()).isEqualTo(alerts);
        return r;
    }

    List<String> unavailableAlerts() {
        return logged("B2B_SITE_PUBLISH_UNAVAILABLE");
    }

    List<String> drifts() {
        return logged("B2B_SITE_DRIFT");
    }

    List<String> logged(String keyword) {
        return appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(m -> m.startsWith(keyword))
                .toList();
    }

    String dbSha256(long runId) {
        return jdbc.sql("SELECT db_sha256 FROM b2b_publish_run WHERE id = ?")
                .param(runId)
                .query((rs, n) -> java.util.Optional.ofNullable(rs.getString(1)))
                .single()
                .orElse(null);
    }

    /** 图片哈希缓存清掉（换了 worker 进程）。 */
    void forgetMedia() {
        List<String> keys = new ArrayList<>(jdbc.sql("SELECT object_key FROM b2b_listing_media")
                .query(String.class)
                .list());
        keys.addAll(jdbc.sql("SELECT cover_key FROM b2b_category")
                .query(String.class)
                .list());
        B2bTestAccess.forgetMedia(ctx, keys);
    }

    int alerts() {
        return (int) appender.list.stream()
                .filter(e -> e.getFormattedMessage().startsWith("B2B_SITE_PUBLISH_FAILED"))
                .count();
    }

    void assertAlerted(int times) {
        assertThat(alerts()).isEqualTo(times);
    }

    static void assertCode(Throwable e, B2bError code) {
        assertThat(e).isInstanceOf(BizException.class);
        assertThat(((BizException) e).code()).isEqualTo(code.code());
    }

    void flag(boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'b2b.site-publish'")
                .param(on ? 1 : 0)
                .update();
        flags.invalidate();
    }

    static LocalDateTime utc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    void at(long runId, String column, int minutesAgo) {
        jdbc.sql("UPDATE b2b_publish_run SET " + column + " = ? WHERE id = ?")
                .params(utc().minusMinutes(minutesAgo), runId)
                .update();
    }

    void expire(long runId) {
        at(runId, "waiting_at", 16);
    }

    void dueForAuto() {
        assertThat(dirty()).isEqualTo(1);
        dueForAutoTimesOnly();
    }

    void dueForAutoTimesOnly() {
        jdbc.sql("UPDATE b2b_publish_request SET updated_at = ? WHERE id = 1")
                .param(utc().minusSeconds(301))
                .update();
    }

    /** 同一条语句的效果与业务写操作一样：待发布并加计数。 */
    void markDirty() {
        jdbc.sql("UPDATE b2b_publish_request SET dirty = 1, dirty_since = ?, generation = generation + 1,"
                        + " updated_at = ? WHERE id = 1")
                .params(utc(), utc())
                .update();
    }

    void clearDirty() {
        jdbc.sql(
                        "UPDATE b2b_publish_request SET dirty = 0, dirty_since = NULL, force_reason = NULL, updated_at = ? WHERE id = 1")
                .param(utc())
                .update();
    }

    int dirty() {
        return jdbc.sql("SELECT dirty FROM b2b_publish_request WHERE id = 1")
                .query(Integer.class)
                .single();
    }

    List<S3Object> objects() {
        return s3.listObjectsV2(l -> l.bucket(SITE_BUCKET)).contents();
    }

    List<String> keys() {
        return objects().stream().map(S3Object::key).sorted().toList();
    }

    byte[] bytes(String key) {
        return s3.getObjectAsBytes(g -> g.bucket(SITE_BUCKET).key(PREFIX + key)).asByteArray();
    }

    String object(String key) {
        return new String(bytes(key), StandardCharsets.UTF_8);
    }

    /** 留一份给站点仓库的校验器对照（target 下，不入库）。 */
    static void dump(String snapshot) throws Exception {
        java.nio.file.Path out = java.nio.file.Path.of("target", "b2b-it-snapshot.json");
        java.nio.file.Files.createDirectories(out.getParent());
        java.nio.file.Files.writeString(out, snapshot);
    }

    static byte[] png(int seed) {
        byte[] b = new byte[256];
        byte[] head = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
        System.arraycopy(head, 0, b, 0, head.length);
        b[20] = (byte) seed;
        return b;
    }

    static String uid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    static Bilingual bi(String en, String zh) {
        return new Bilingual(en, zh);
    }

    long category(String slug) {
        String cover = "product/2026/11/cover-" + uid() + ".png";
        storage.put(cover, "image/png", png(99));
        return categories.save(new SaveB2bCategoryCommand(
                null, null, slug, bi("Gifts", "礼品"), bi("Gifts.", "礼品。"), cover, bi("Gifts", "礼品"), 1, List.of(), OP));
    }

    long anyCategory() {
        List<CategoryAdminApi.B2bCategoryView> all = categories.list();
        return all.isEmpty() ? category("gifts") : all.getFirst().id();
    }

    Item listing(String ref, byte[] image) {
        return listing(ref, image, anyCategory());
    }

    Item listing(String ref, byte[] image, long category) {
        long family = family();
        long product = product(family);
        String key = "product/2026/11/" + uid() + ".png";
        storage.put(key, "image/png", image);
        String slug = "l-" + uid();
        long id = listings.save(new SaveListingCommand(
                null,
                null,
                family,
                List.of(product),
                ref,
                slug,
                category,
                1,
                content("Pin " + ref),
                List.of(new MediaItem(key, bi("Pin", "徽章"))),
                OP));
        listings.publish(id, 0, OP);
        return new Item(id, product, slug, key);
    }

    long family() {
        return catalog.saveFamily(new CatalogAdminApi.SaveFamilyCommand(
                null, null, leaf, null, "Family " + uid(), null, List.of(), List.of(), OP));
    }

    long product(long family) {
        return catalog.saveProduct(new CatalogAdminApi.SaveProductCommand(
                        UUID.randomUUID().toString(),
                        null,
                        null,
                        family,
                        ProductType.GOODS,
                        null,
                        null,
                        null,
                        "Product " + uid(),
                        List.of(),
                        List.of(),
                        null,
                        List.of(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        DataSource.PLATFORM,
                        List.of(),
                        List.of(),
                        null,
                        OP))
                .productId();
    }

    /** 直接改库（关联产品不属于原来的款时，正常的保存会拒绝）。 */
    void editTitle2(long listingId, String title) {
        jdbc.sql("UPDATE b2b_listing SET content = JSON_SET(content, '$.title.en', ?) WHERE id = ?")
                .params(title, listingId)
                .update();
        markDirty();
    }

    void editTitle(String ref, String title) {
        long id = jdbc.sql("SELECT id FROM b2b_listing WHERE ref_no = ?")
                .param(ref)
                .query(Long.class)
                .single();
        B2bListingView v = listings.get(id);
        listings.save(new SaveListingCommand(
                id,
                v.version(),
                v.familyId(),
                v.productIds(),
                v.refNo(),
                v.slug(),
                v.categoryId(),
                v.sort(),
                content(title),
                v.media(),
                OP));
    }

    static ListingContent content(String titleEn) {
        return new ListingContent(
                bi(titleEn, "珐琅徽章"),
                bi("Playful pins.", "俏皮徽章。"),
                bi("Hard enamel pins \"gold\".", "硬珐琅胸针。\n第二行"),
                bi("Custom", "可定制"),
                new BilingualList(List.of("Any shape"), List.of("任意造型")),
                null,
                bi("Events", "活动"),
                List.of(new SpecRow(bi("Material", "材质"), bi("Iron", "铁"))),
                bi("Shape", "造型"),
                null,
                new BilingualList(List.of("Opp bag"), List.of("OPP 袋")),
                null,
                null,
                null,
                null,
                null);
    }

    void kbArticle(String code, boolean published) {
        long id = kb.saveDraft(
                new SaveKbDraftCommand(null, code, KbCategory.FAQ, 1, bi("Question", "问题"), bi("Answer", "回答"), OP));
        if (published) {
            kb.publish(id, OP);
        }
    }

    long backendCategory(long parent, String name) {
        return catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, parent, name, 1, null, null, null, List.of(), null, null));
    }
}
