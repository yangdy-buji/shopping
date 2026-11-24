package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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

    @Autowired
    ObjectStorage storage;

    @Autowired
    DbFeatureFlags flags;

    @MockitoSpyBean
    SiteStorage site;

    @MockitoSpyBean
    RedirectRepository redirects;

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
                .doesNotContain(String.valueOf(OP));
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
        PublishRunView failed = publishNow();
        assertThat(failed.status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(failed.failCode()).isEqualTo(PublishFailCode.HOOK_FAILED);
        assertThat(failed.failDetail()).isEqualTo("http-500");
        assertThat(dirty()).as("没成功不清标记").isEqualTo(1);
        assertAlerted(1);
        hookStatus = 200;
        PublishRunView second = publishNow();
        assertThat(second.status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        assertThat(second.contentSha256()).isEqualTo(failed.contentSha256());
        expire(second.id());
        B2bTestAccess.liveCheckOnce(ctx);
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
        assertFailsWithoutUpload(PublishFailCode.EMPTY_CATEGORIES);
        long cat = category("gifts");
        assertFailsWithoutUpload(PublishFailCode.EMPTY_LISTINGS);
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
        assertThat(publishOnce()).isFalse();
        long first = publish.status().last().id();
        at(first, "updated_at", 16);
        assertThat(publishOnce()).as("隔一段时间再试").isTrue();
        assertThat(HOOKS).hasValue(2);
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

    @Test
    void notLiveIn15MinutesFailsAndWarns() {
        listing("VS-1", png(1));
        PublishRunView r = publishNow();
        at(r.id(), "building_at", 14);
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.WAITING_LIVE);
        expire(r.id());
        B2bTestAccess.liveCheckOnce(ctx);
        assertThat(run(r.id()).status()).isEqualTo(PublishRunStatus.FAILED);
        assertThat(run(r.id()).failCode()).isEqualTo(PublishFailCode.NOT_LIVE);
        assertAlerted(1);
        B2bTestAccess.liveCheckOnce(ctx);
        assertAlerted(1);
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

    @Test
    void hookUrlAndKeysNeverInDatabaseOrLogs() {
        listing("VS-1", png(1));
        hookStatus = 404;
        publishNow();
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

    record Item(long id, long productId, String slug, String imageKey) {}

    boolean publishOnce() {
        return B2bTestAccess.publishOnce(ctx);
    }

    PublishRunView publishNow() {
        long id = publish.request(OP);
        publishOnce();
        return run(id);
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
        at(runId, "building_at", 16);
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
        jdbc.sql("UPDATE b2b_publish_request SET dirty = 0, dirty_since = NULL, updated_at = ? WHERE id = 1")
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
        long family = catalog.saveFamily(new CatalogAdminApi.SaveFamilyCommand(
                null, null, leaf, null, "Family " + uid(), null, List.of(), List.of(), OP));
        long product = catalog.saveProduct(new CatalogAdminApi.SaveProductCommand(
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
