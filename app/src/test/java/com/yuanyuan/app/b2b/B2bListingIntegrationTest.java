package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.SaveB2bCategoryCommand;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingQuery;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingAdminApi.CreateListingWithProductCommand;
import com.yuanyuan.b2b.api.ListingAdminApi.SaveListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingStatus;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.RedirectAdminApi;
import com.yuanyuan.b2b.api.RedirectAdminApi.B2bRedirectView;
import com.yuanyuan.b2b.api.RedirectAdminApi.RedirectKind;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.b2b.application.B2bTestAccess;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.EntityTagApi;
import com.yuanyuan.product.api.InputType;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.VariantAttr;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/** B2B 步 1 T3：商品展示内容（建改、乐观锁、slug 锁定、发布判定、同时建产品、封禁联动、停产待办）。 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bListingIntegrationTest {

    static final long OP = 7101L;
    static final String COVER = "product/2026/11/cover.webp";
    static final Duration WAIT = Duration.ofSeconds(30);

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
    JdbcClient jdbc;

    @Autowired
    CategoryAdminApi categories;

    @Autowired
    ListingAdminApi listings;

    @Autowired
    RedirectAdminApi redirects;

    @Autowired
    org.springframework.context.ApplicationContext ctx;

    @Autowired
    CatalogAdminApi catalog;

    @Autowired
    EntityTagApi tags;

    @Autowired
    List<TodoCountApi> todos;

    @Autowired
    PlatformTransactionManager txManager;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    com.yuanyuan.config.application.DbFeatureFlags featureFlags;

    long leaf;
    long b2bCategory;

    @BeforeAll
    void catalogTree() {
        String tag = uid();
        long root = backendCategory(0, "B2B Listing Root " + tag);
        leaf = backendCategory(root, "B2B Listing Leaf " + tag);
        b2bCategory = newB2bCategory();
    }

    // ---------------------------------------------------------------- 建与改

    @Test
    void saveRoundTripAndSearch() {
        Ref p = newProduct();
        long cat = newB2bCategory();
        String ref = ref();
        long id = listings.save(command(null, null, p, ref, slug(), cat, fullContent("Round trip"), images(2)));
        B2bListingView v = listings.get(id);
        assertThat(v.status()).isEqualTo(ListingStatus.DRAFT);
        assertThat(v.version()).isZero();
        assertThat(v.familyId()).isEqualTo(p.familyId());
        assertThat(v.productIds()).containsExactly(p.productId());
        assertThat(v.content()).isEqualTo(fullContent("Round trip"));
        assertThat(v.media()).isEqualTo(images(2));
        assertThat(v.firstPublishedAt()).isNull();

        // 改：内容、图片、产品列表整体替换
        listings.save(command(id, 0, p, ref, v.slug(), cat, fullContent("Round trip 2"), images(1)));
        B2bListingView v1 = listings.get(id);
        assertThat(v1.version()).isEqualTo(1);
        assertThat(v1.content().title().en()).isEqualTo("Round trip 2");
        assertThat(v1.media()).hasSize(1);

        assertThat(ids(new B2bListingQuery(cat, null, null))).containsExactly(id);
        assertThat(ids(new B2bListingQuery(cat, ListingStatus.PUBLISHED, null))).isEmpty();
        assertThat(ids(new B2bListingQuery(null, ListingStatus.DRAFT, ref.toLowerCase())))
                .containsExactly(id);
        assertThat(ids(new B2bListingQuery(cat, null, "ROUND TRIP"))).containsExactly(id);
        assertThat(ids(new B2bListingQuery(cat, null, "珐琅"))).containsExactly(id);
        assertThat(ids(new B2bListingQuery(cat, null, "%"))).isEmpty();
        assertThatThrownBy(() -> listings.get(1L)).satisfies(e -> assertCode(e, B2bError.B2B_NOT_FOUND));
    }

    @Test
    void refTaken() {
        Ref p = newProduct();
        String ref = ref();
        listings.save(draft(p, ref, slug()));
        assertThatThrownBy(() -> listings.save(draft(p, ref, slug())))
                .satisfies(e -> assertCode(e, B2bError.B2B_REF_TAKEN));
    }

    @Test
    void slugTaken() {
        Ref p = newProduct();
        String slug = slug();
        listings.save(draft(p, ref(), slug));
        assertThatThrownBy(() -> listings.save(draft(p, ref(), slug)))
                .satisfies(e -> assertCode(e, B2bError.B2B_SLUG_TAKEN));
    }

    @Test
    void slugLockedAfterFirstPublish() {
        Ref p = newProduct();
        String ref = ref();
        long id = listings.save(draft(p, ref, slug()));
        // 首发前可以改
        String slug = slug();
        listings.save(command(id, 0, p, ref, slug, b2bCategory, fullContent("Pin"), images(1)));
        listings.publish(id, 1, OP);
        listings.unpublish(id, 2, "SEASON_END", OP);
        assertThatThrownBy(
                        () -> listings.save(command(id, 3, p, ref, slug(), b2bCategory, fullContent("Pin"), images(1))))
                .satisfies(e -> assertCode(e, B2bError.B2B_SLUG_LOCKED));
        listings.save(command(id, 3, p, ref, slug, b2bCategory, fullContent("Pin 2"), images(1)));
        assertThat(listings.get(id).slug()).isEqualTo(slug);
    }

    /** 站点旧跳转占用的链接名：建、改名、同时建产品都拒绝，页面永远会被 301 到别处。 */
    @Test
    void slugTakenByALegacyRedirectIsRejected() {
        Ref p = newProduct();
        assertThatThrownBy(() -> listings.save(draft(p, ref(), "ceramic-mug")))
                .satisfies(e -> assertCode(e, B2bError.B2B_SLUG_RESERVED));
        String ref = ref();
        long id = listings.save(draft(p, ref, slug()));
        assertThatThrownBy(() -> listings.save(
                        command(id, 0, p, ref, "soy-wax-candle", b2bCategory, fullContent("Pin"), images(1))))
                .satisfies(e -> assertCode(e, B2bError.B2B_SLUG_RESERVED));
        long families = count("product_family");
        assertThatThrownBy(() -> listings.createWithProduct(
                        withProduct(UUID.randomUUID().toString(), ref(), "custom-canvas-tote")))
                .satisfies(e -> assertCode(e, B2bError.B2B_SLUG_RESERVED));
        assertThat(count("product_family")).isEqualTo(families);
        // 早先存下的草稿：发布判定拦下（展示与执行同一处），改名后可以发布
        jdbc.sql("UPDATE b2b_listing SET slug = 'stoneware-mug' WHERE id = ?")
                .param(id)
                .update();
        assertThat(listings.check(id).reasonKeys()).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.slugReserved");
        assertThatThrownBy(() -> listings.publish(id, 0, OP)).satisfies(e -> {
            assertCode(e, B2bError.B2B_LISTING_NOT_PUBLISHABLE);
            assertThat(reasons(e)).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.slugReserved");
        });
        listings.save(command(id, 0, p, ref, slug(), b2bCategory, fullContent("Pin"), images(1)));
        listings.publish(id, 1, OP);
    }

    /** 快照契约拒绝的输入在保存时就拦下（slug 80、参考编号、起订量、图片 key 只能是公开前缀下的图片）。 */
    @Test
    void invalidInputRejected() {
        Ref p = newProduct();
        SaveListingCommand ok = draft(p, ref(), "a".repeat(70) + "-" + uid());
        listings.save(ok);
        for (SaveListingCommand bad : List.of(
                draft(p, ref(), "a".repeat(81)),
                draft(p, ref(), "Bad_Slug"),
                draft(p, ref(), "catalog"),
                draft(p, "R".repeat(33), slug()),
                draft(p, " ", slug()),
                command(null, null, p, ref(), slug(), b2bCategory, withMoq(0), images(1)),
                command(null, null, p, ref(), slug(), b2bCategory, fullContent("x"), key("aftersale/1/2.jpg")),
                command(null, null, p, ref(), slug(), b2bCategory, fullContent("x"), key("product/../a/2.jpg")),
                command(null, null, p, ref(), slug(), b2bCategory, fullContent("x"), key("product/2.gif")),
                command(
                        null,
                        null,
                        p,
                        ref(),
                        slug(),
                        b2bCategory,
                        fullContent("x"),
                        key("https://x.test/product/1.jpg")),
                command(null, null, p, ref(), slug(), b2bCategory, null, images(1)))) {
            assertThatThrownBy(() -> listings.save(bad))
                    .as(bad.toString())
                    .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("COMMON_INVALID_ARGUMENT"));
        }
        assertThatThrownBy(() ->
                        listings.save(command(null, null, p, ref(), slug(), 999_999L, fullContent("x"), images(1))))
                .satisfies(e -> assertCode(e, B2bError.B2B_NOT_FOUND));
    }

    @Test
    void productOutsideFamilyRejected() {
        Ref a = newProduct();
        Ref b = newProduct();
        Ref mixed = new Ref(a.familyId(), b.productId());
        assertThatThrownBy(() -> listings.save(draft(mixed, ref(), slug())))
                .satisfies(e -> assertCode(e, B2bError.B2B_NOT_FOUND));
        assertThatThrownBy(() -> listings.save(draft(new Ref(a.familyId(), 12345L), ref(), slug())))
                .satisfies(e -> assertCode(e, B2bError.B2B_NOT_FOUND));
    }

    @Test
    void concurrentSaveConflict() throws Exception {
        Ref p = newProduct();
        String ref = ref();
        String slug = slug();
        long id = listings.save(draft(p, ref, slug));
        List<Throwable> errors = race(
                () -> listings.save(command(id, 0, p, ref, slug, b2bCategory, fullContent("A"), images(1))),
                () -> listings.save(command(id, 0, p, ref, slug, b2bCategory, fullContent("B"), images(1))));
        assertThat(errors).hasSize(1);
        assertCode(errors.getFirst(), B2bError.B2B_CONFLICT);
        assertThat(listings.get(id).version()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 发布

    @Test
    void publishRejectedReturnsReasons() {
        Ref p = newProduct();
        ListingContent c = new ListingContent(
                new Bilingual("Only English", ""),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
        long id = listings.save(command(null, null, p, ref(), slug(), b2bCategory, c, List.of()));
        assertThat(listings.check(id).ok()).isFalse();
        assertThatThrownBy(() -> listings.publish(id, 0, OP)).satisfies(e -> {
            assertCode(e, B2bError.B2B_LISTING_NOT_PUBLISHABLE);
            assertThat(reasons(e))
                    .containsExactly(
                            "B2B_LISTING_NOT_PUBLISHABLE.title",
                            "B2B_LISTING_NOT_PUBLISHABLE.description",
                            "B2B_LISTING_NOT_PUBLISHABLE.short",
                            "B2B_LISTING_NOT_PUBLISHABLE.image",
                            "B2B_LISTING_NOT_PUBLISHABLE.specs");
            assertThat(reasons(e)).isEqualTo(listings.check(id).reasonKeys());
        });
        assertThat(listings.get(id).status()).isEqualTo(ListingStatus.DRAFT);
    }

    @Test
    void blockedTermsCoverEveryTextField() {
        assertPublishable(contentWithTags("第一步选图案", "Pick your artwork first"));
        assertBlocked(contentWithTags("行业第一", "Great"));
        assertBlocked(contentWithTags("好", "see 1688.com"));
        Ref p = newProduct();
        long id = listings.save(command(
                null,
                null,
                p,
                ref(),
                slug(),
                b2bCategory,
                fullContent("Pin"),
                List.of(new MediaItem("product/2026/11/1.jpg", new Bilingual("from our supplier", "图")))));
        assertThat(listings.check(id).reasonKeys()).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.blockedTerm");
    }

    /** 设计 §4.1：开关 agent.content-guard 打开时发布判定再过内容红线（产地声明等）；默认关，不影响现状。 */
    @Test
    void contentGuardAppliesOnlyWhenFlagIsOn() {
        ListingContent origin = fullContent("Made in USA enamel pins");
        long id = listings.save(command(null, null, newProduct(), ref(), slug(), b2bCategory, origin, images(1)));
        setContentGuard(false);
        assertThat(listings.check(id).reasonKeys()).isEmpty();
        setContentGuard(true);
        try {
            assertThat(listings.check(id).reasonKeys()).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.contentGuard");
            assertPublishable(fullContent("Enamel pins"));
            B2bListingView v = listings.get(id);
            assertThatThrownBy(() -> listings.publish(id, v.version(), OP))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.details().get("reasons"))
                                    .isEqualTo(List.of("B2B_LISTING_NOT_PUBLISHABLE.contentGuard")));
        } finally {
            setContentGuard(false);
        }
    }

    void setContentGuard(boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'agent.content-guard'")
                .params(on ? 1 : 0)
                .update();
        featureFlags.invalidate();
    }

    @Test
    void seededTermOnlyReplacesTheBareWord() {
        List<String> terms = jdbc.sql(
                        "SELECT config_value FROM sys_config WHERE config_key = 'b2b.listing.blocked-terms'")
                .query(String.class)
                .single()
                .lines()
                .toList();
        assertThat(terms)
                .doesNotContain("第一")
                .contains("行业第一", "全国第一", "销量第一", "第一品牌")
                .contains("alibaba", "最佳", "国家级");
        assertThat(terms).hasSize(29);
    }

    /** 迁移只改仍是初稿的值，运营改过的不动（在回滚的事务里重跑迁移语句）。 */
    @Test
    void blockedTermsMigrationKeepsOperatorEdits() throws Exception {
        String sql = migration("V202612229434__config__b2b_blocked_terms.sql");
        String seed = migration("V202612229431__config__b2b_identity_flags.sql");
        int from = seed.indexOf("'alibaba") + 1;
        String seeded = seed.substring(from, seed.indexOf('\'', from));
        assertThat(afterMigration(sql, seeded)).contains("行业第一").doesNotContain("\n第一\n");
        String edited = seeded.replace("taobao\n", "");
        assertThat(afterMigration(sql, edited)).isEqualTo(edited);
        assertThat(afterMigration(sql, seeded + "\n新词")).isEqualTo(seeded + "\n新词");
    }

    String afterMigration(String sql, String value) {
        return new TransactionTemplate(txManager).execute(st -> {
            st.setRollbackOnly();
            jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = 'b2b.listing.blocked-terms'")
                    .param(value)
                    .update();
            jdbc.sql(sql).update();
            return jdbc.sql("SELECT config_value FROM sys_config WHERE config_key = 'b2b.listing.blocked-terms'")
                    .query(String.class)
                    .single();
        });
    }

    /** 迁移全文（去掉注释行与末尾分号）。 */
    static String migration(String file) throws Exception {
        try (java.io.InputStream in = B2bListingIntegrationTest.class.getResourceAsStream("/db/migration/" + file)) {
            String sql = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> !l.startsWith("--"))
                    .collect(java.util.stream.Collectors.joining("\n"))
                    .strip();
            return sql.endsWith(";") ? sql.substring(0, sql.length() - 1) : sql;
        }
    }

    @Test
    void publishUnpublishMarkDirtyButDraftsDoNot() {
        Ref p = newProduct();
        resetDirty();
        long id = listings.save(draft(p, ref(), slug()));
        assertThat(dirty()).isZero();
        listings.publish(id, 0, OP);
        assertThat(dirty()).isEqualTo(1);
        B2bListingView v = listings.get(id);
        assertThat(v.status()).isEqualTo(ListingStatus.PUBLISHED);
        assertThat(v.firstPublishedAt()).isNotNull();
        resetDirty();
        // 再点一次发布不重复处理；旧版本冲突
        listings.publish(id, v.version(), OP);
        assertThat(listings.get(id).version()).isEqualTo(v.version());
        assertThat(dirty()).isZero();
        assertThatThrownBy(() -> listings.publish(id, 0, OP)).satisfies(e -> assertCode(e, B2bError.B2B_CONFLICT));

        listings.unpublish(id, v.version(), "SEASON_END", OP);
        assertThat(dirty()).isEqualTo(1);
        B2bListingView down = listings.get(id);
        assertThat(down.status()).isEqualTo(ListingStatus.UNPUBLISHED);
        assertThat(down.unpublishReason()).isEqualTo("SEASON_END");
        assertThatThrownBy(() -> listings.unpublish(id, down.version(), "AGAIN", OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_CONFLICT));
        assertThatThrownBy(() -> listings.unpublish(id, down.version(), " ", OP))
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("COMMON_INVALID_ARGUMENT"));

        listings.publish(id, down.version(), OP);
        B2bListingView again = listings.get(id);
        assertThat(again.unpublishReason()).isNull();
        assertThat(again.firstPublishedAt()).isEqualTo(v.firstPublishedAt());
    }

    /** 已发布的内容改了照样要满足发布条件：不满足的保存被拒、线上内容不变。 */
    @Test
    void publishedListingCannotBeSavedIntoAnInvalidState() {
        Ref p = newProduct();
        String ref = ref();
        String slug = slug();
        long id = listings.save(draft(p, ref, slug));
        listings.publish(id, 0, OP);
        int v = listings.get(id).version();
        long disabled = newB2bCategory();
        categories.setEnabled(disabled, 0, false, OP);
        resetDirty();
        for (SaveListingCommand bad : List.of(
                command(id, v, p, ref, slug, b2bCategory, contentWithTags("货源稳定", "x"), images(1)),
                command(id, v, p, ref, slug, b2bCategory, fullContent("Pin"), List.of()),
                command(id, v, p, ref, slug, disabled, fullContent("Pin"), images(1)),
                new SaveListingCommand(
                        id,
                        v,
                        p.familyId(),
                        List.of(),
                        ref,
                        slug,
                        b2bCategory,
                        1,
                        fullContent("Pin"),
                        images(1),
                        OP))) {
            assertThatThrownBy(() -> listings.save(bad)).satisfies(e -> {
                assertCode(e, B2bError.B2B_LISTING_NOT_PUBLISHABLE);
                assertThat(reasons(e)).hasSize(1);
            });
        }
        assertThat(listings.get(id).version()).isEqualTo(v);
        assertThat(listings.get(id).productIds()).containsExactly(p.productId());
        assertThat(listings.get(id).media()).hasSize(1);
        assertThat(dirty()).isZero();

        listings.save(command(id, v, p, ref, slug, b2bCategory, fullContent("Pin, revised"), images(2)));
        assertThat(listings.get(id).status()).isEqualTo(ListingStatus.PUBLISHED);
        assertThat(dirty()).isEqualTo(1);
    }

    /** 站点快照契约要求类目有封面：类目没有封面时不能发布，补上封面后可以；没有封面的类目本身仍可保存。 */
    @Test
    void incompleteCategoryIsNotPublishable() {
        Ref p = newProduct();
        long cat = coverlessCategory();
        long id = listings.save(command(null, null, p, ref(), slug(), cat, fullContent("Pin"), images(1)));
        assertThat(listings.check(id).reasonKeys()).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.category");
        assertThatThrownBy(() -> listings.publish(id, 0, OP)).satisfies(e -> {
            assertCode(e, B2bError.B2B_LISTING_NOT_PUBLISHABLE);
            assertThat(reasons(e)).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.category");
        });
        // 已发布的内容也不能挪进去
        long live = published(p);
        B2bListingView v = listings.get(live);
        assertThatThrownBy(() ->
                        listings.save(command(live, v.version(), p, v.refNo(), v.slug(), cat, v.content(), v.media())))
                .satisfies(e -> assertThat(reasons(e)).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.category"));

        categories.save(coverEdit(cat, 0, COVER));
        listings.publish(id, 0, OP);
        assertThat(listings.get(id).status()).isEqualTo(ListingStatus.PUBLISHED);
        // 有已发布内容的启用类目不能改得不完整；完整的改动照常
        assertThatThrownBy(() -> categories.save(coverEdit(cat, 1, null)))
                .satisfies(e -> assertCode(e, B2bError.B2B_CATEGORY_IN_USE));
        categories.save(coverEdit(cat, 1, "product/2026/11/cover2.jpg"));
        // 下架后可以去掉封面
        listings.unpublish(id, listings.get(id).version(), "SEASON_END", OP);
        categories.save(coverEdit(cat, 2, null));
    }

    /** 去掉封面要等正在进行的发布：发布提交后看到已发布内容，拒绝。 */
    @Test
    void removingCoverWaitsForPublish() throws Exception {
        Ref p = newProduct();
        long cat = newB2bCategory();
        long id = listings.save(command(null, null, p, ref(), slug(), cat, fullContent("Pin"), images(1)));
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> publisher = pool.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(st -> {
                listings.publish(id, 0, OP);
                held.countDown();
                awaitQuietly(release);
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            Future<?> editor = pool.submit(() -> categories.save(coverEdit(cat, 0, null)));
            Thread.sleep(700);
            assertThat(editor.isDone()).isFalse();
            release.countDown();
            publisher.get(30, TimeUnit.SECONDS);
            assertThatThrownBy(() -> editor.get(30, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .satisfies(e -> assertCode(e.getCause(), B2bError.B2B_CATEGORY_IN_USE));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /** 外层事务的快照早于别人的改动（REPEATABLE READ）：不能按旧快照判定后发布。 */
    @Test
    void publishDoesNotJudgeOnAStaleSnapshot() {
        Ref p = newProduct();
        String ref = ref();
        String slug = slug();
        long id = listings.save(draft(p, ref, slug));
        assertThatThrownBy(() -> inStaleSnapshot(
                        () -> listings.save(command(id, 0, p, ref, slug, b2bCategory, fullContent("Pin"), List.of())),
                        () -> listings.publish(id, 1, OP)))
                .satisfies(e -> assertCode(e, B2bError.B2B_CONFLICT));
        assertThat(listings.get(id).status()).isEqualTo(ListingStatus.DRAFT);
    }

    /** 锁后用当前读取关联产品：快照里没有的关联行不会重复插入。 */
    @Test
    void saveReadsRelationsAfterTheLock() {
        Two two = newVariants();
        Ref a = new Ref(two.familyId(), two.first());
        String ref = ref();
        String slug = slug();
        long id = listings.save(command(null, null, a, ref, slug, b2bCategory, fullContent("Pin"), images(1)));
        List<Long> both = List.of(two.first(), two.second());
        inStaleSnapshot(
                () -> listings.save(new SaveListingCommand(
                        id, 0, two.familyId(), both, ref, slug, b2bCategory, 1, fullContent("B"), images(1), OP)),
                () -> listings.save(new SaveListingCommand(
                        id, 1, two.familyId(), both, ref, slug, b2bCategory, 1, fullContent("C"), images(1), OP)));
        assertThat(listings.get(id).productIds()).containsExactlyInAnyOrderElementsOf(both);
        assertThat(listings.get(id).version()).isEqualTo(2);
    }

    /** 关联的产品在产品库里查不到：不能发布。 */
    @Test
    void unknownProductIsNotPublishable() {
        long id = listings.save(draft(newProduct(), ref(), slug()));
        jdbc.sql(
                        "INSERT INTO b2b_listing_product (listing_id, product_id, created_at) VALUES (?, 424242, UTC_TIMESTAMP(3))")
                .param(id)
                .update();
        assertThat(listings.check(id).reasonKeys()).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.noProduct");
        assertThatThrownBy(() -> listings.publish(id, 0, OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_LISTING_NOT_PUBLISHABLE));
    }

    /** 停用类目与发布锁同一行：停用先持锁时，发布等它提交，之后按停用后的类目判定。 */
    @Test
    void publishWaitsForCategoryDisable() throws Exception {
        Ref p = newProduct();
        long cat = newB2bCategory();
        long id = listings.save(command(null, null, p, ref(), slug(), cat, fullContent("Pin"), images(1)));
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> disabler = pool.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(st -> {
                categories.setEnabled(cat, 0, false, OP);
                held.countDown();
                awaitQuietly(release);
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            Future<?> publisher = pool.submit(() -> listings.publish(id, 0, OP));
            Thread.sleep(700);
            assertThat(publisher.isDone())
                    .as("publish waits for the category row")
                    .isFalse();
            release.countDown();
            disabler.get(30, TimeUnit.SECONDS);
            assertThatThrownBy(() -> publisher.get(30, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .satisfies(e -> {
                        assertCode(e.getCause(), B2bError.B2B_LISTING_NOT_PUBLISHABLE);
                        assertThat(reasons(e.getCause())).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.category");
                    });
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(listings.get(id).status()).isEqualTo(ListingStatus.DRAFT);
    }

    // ---------------------------------------------------------------- 同时建产品

    @Test
    void createWithProductIsAtomic() {
        String slug = slug();
        listings.save(draft(newProduct(), ref(), slug));
        long families = count("product_family");
        long products = count("product");
        long entityTags = count("entity_tag");
        assertThatThrownBy(() ->
                        listings.createWithProduct(withProduct(UUID.randomUUID().toString(), ref(), slug)))
                .satisfies(e -> assertCode(e, B2bError.B2B_SLUG_TAKEN));
        assertThat(count("product_family")).isEqualTo(families);
        assertThat(count("product")).isEqualTo(products);
        assertThat(count("entity_tag")).isEqualTo(entityTags);
        // 失败的请求换个 slug 用同一 requestId 重试能成功（没有留下幂等记录）
        String requestId = UUID.randomUUID().toString();
        assertThatThrownBy(() -> listings.createWithProduct(withProduct(requestId, ref(), slug)))
                .isInstanceOf(BizException.class);
        assertThat(listings.createWithProduct(withProduct(requestId, ref(), slug())))
                .isPositive();
    }

    /** 产品只能建在所选展示类目绑定的叶子类目下（后台限制之外，服务端再查一次）。 */
    @Test
    void createWithProductOnlyUnderABoundLeaf() {
        long other = backendCategory(0, "B2B unbound leaf " + uid());
        long families = count("product_family");
        for (long backend : new long[] {other, 999_999_999L}) {
            assertThatThrownBy(() -> listings.createWithProduct(
                            withProduct(UUID.randomUUID().toString(), b2bCategory, backend)))
                    .satisfies(e -> assertCode(e, B2bError.B2B_CATEGORY_NOT_BOUND));
        }
        long unbound = coverlessCategory();
        assertThatThrownBy(() ->
                        listings.createWithProduct(withProduct(UUID.randomUUID().toString(), unbound, leaf)))
                .satisfies(e -> assertCode(e, B2bError.B2B_CATEGORY_NOT_BOUND));
        assertThat(count("product_family")).isEqualTo(families);
        // 绑定好就可以；已经成功的请求重放不受后来的绑定影响
        categories.save(coverEdit(b2bCategory, categoryVersion(b2bCategory), COVER, List.of(leaf, other)));
        CreateListingWithProductCommand ok = withProduct(UUID.randomUUID().toString(), b2bCategory, other);
        long id = listings.createWithProduct(ok);
        assertThat(catalog.getProduct(listings.get(id).productIds().getFirst()).categoryId())
                .isEqualTo(other);
        categories.save(coverEdit(b2bCategory, categoryVersion(b2bCategory), COVER, List.of(leaf)));
        assertThat(listings.createWithProduct(ok)).isEqualTo(id);
    }

    /** 外层事务的快照早于解绑：按最新的绑定判定。 */
    @Test
    void boundLeafIsReadAfterTheLock() {
        long cat = newB2bCategory();
        assertThatThrownBy(() -> inStaleSnapshot(
                        () -> categories.save(coverEdit(cat, 0, COVER, List.of())),
                        () -> listings.createWithProduct(
                                withProduct(UUID.randomUUID().toString(), cat, leaf))))
                .satisfies(e -> assertCode(e, B2bError.B2B_CATEGORY_NOT_BOUND));
    }

    @Test
    void createWithProductTwiceSameRequestCreatesOne() throws Exception {
        String requestId = UUID.randomUUID().toString();
        CreateListingWithProductCommand cmd = withProduct(requestId, ref(), slug());
        long products = count("product");
        long families = count("product_family");
        long first = listings.createWithProduct(cmd);
        assertThat(listings.createWithProduct(cmd)).isEqualTo(first);
        // 参考编号在两次之间改过，重放仍返回同一条
        B2bListingView v = listings.get(first);
        listings.save(command(
                first,
                0,
                new Ref(v.familyId(), v.productIds().getFirst()),
                ref(),
                v.slug(),
                b2bCategory,
                v.content(),
                v.media()));
        assertThat(listings.createWithProduct(cmd)).isEqualTo(first);
        assertThat(count("product")).isEqualTo(products + 1);
        assertThat(count("product_family")).isEqualTo(families + 1);

        // 并发两次：只建一套，两次都返回同一个 id
        CreateListingWithProductCommand c2 = withProduct(UUID.randomUUID().toString(), ref(), slug());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Long>> fs =
                    pool.invokeAll(List.of(() -> listings.createWithProduct(c2), () -> listings.createWithProduct(c2)));
            assertThat(fs.get(0).get()).isEqualTo(fs.get(1).get());
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("product")).isEqualTo(products + 2);
        assertThat(count("product_family")).isEqualTo(families + 2);

        // 参考编号已被别的请求用掉
        B2bListingView taken = listings.get(first);
        assertThatThrownBy(() ->
                        listings.createWithProduct(withProduct(UUID.randomUUID().toString(), taken.refNo(), slug())))
                .satisfies(e -> assertCode(e, B2bError.B2B_REF_TAKEN));
    }

    @Test
    void productTaggedAndNoOffer() {
        long id = listings.createWithProduct(withProduct(UUID.randomUUID().toString(), ref(), slug()));
        B2bListingView v = listings.get(id);
        assertThat(v.status()).isEqualTo(ListingStatus.DRAFT);
        assertThat(v.productIds()).hasSize(1);
        long productId = v.productIds().getFirst();
        CatalogAdminApi.ProductAdminView p = catalog.getProduct(productId);
        assertThat(p.familyId()).isEqualTo(v.familyId());
        assertThat(p.categoryId()).isEqualTo(leaf);
        assertThat(p.title()).isEqualTo("B2B product title");
        assertThat(p.type()).isEqualTo(ProductType.GOODS);
        assertThat(p.dataSource()).isEqualTo(DataSource.PLATFORM);
        assertThat(p.mainImage()).endsWith("/product/2026/11/1.jpg");
        assertThat(p.media()).hasSize(1);
        assertThat(p.variantAttrs()).isEmpty();
        assertThat(tags.listTags(EntityTagApi.PRODUCT, productId))
                .singleElement()
                .satisfies(t -> {
                    assertThat(t.code()).isEqualTo("plat.b2b");
                    assertThat(t.source()).isEqualTo("SYSTEM");
                });
        assertThat(jdbc.sql("SELECT COUNT(*) FROM offer WHERE product_id = ?")
                        .param(productId)
                        .query(Long.class)
                        .single())
                .isZero();
        listings.publish(id, 0, OP);
        assertThat(listings.get(id).status()).isEqualTo(ListingStatus.PUBLISHED);
    }

    /** 产品库的标题与替代文本列宽 255：超长给参数错误，不落到数据库报错。 */
    @Test
    void overlongTitleAndAltRejected() {
        CreateListingWithProductCommand ok = withProduct(UUID.randomUUID().toString(), ref(), slug());
        assertInvalid(() -> listings.createWithProduct(new CreateListingWithProductCommand(
                UUID.randomUUID().toString(), leaf, "T".repeat(256), ok.listing())));
        Ref p = newProduct();
        for (Bilingual alt : List.of(bi("a".repeat(256), "甲"), bi("a", "甲".repeat(256)))) {
            assertInvalid(() -> listings.save(command(
                    null,
                    null,
                    p,
                    ref(),
                    slug(),
                    b2bCategory,
                    fullContent("Pin"),
                    List.of(new MediaItem("product/1.jpg", alt)))));
        }
        listings.save(command(
                null,
                null,
                p,
                ref(),
                slug(),
                b2bCategory,
                fullContent("Pin"),
                List.of(new MediaItem("product/1.jpg", bi("a".repeat(255), "甲".repeat(255))))));
    }

    static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("COMMON_INVALID_ARGUMENT"));
    }

    // ---------------------------------------------------------------- 站点跳转（b2b-#42）

    /** 下架：两个商品页 301 到同语言的类目页，指向它的跳转改指类目页（不留链）；重新上架删掉以它为来源的跳转。快照始终能过站点校验。 */
    @Test
    void unpublishRedirectsToTheCategoryAndRepublishRemovesIt() {
        String cat = categories.get(b2bCategory).slug();
        published(newProduct()); // 快照里至少有一个商品
        String slug = slug();
        long id = listings.save(draft(newProduct(), ref(), slug));
        listings.publish(id, 0, OP);
        String old = "/old-" + uid();
        long manual = redirects.create(old, "/product-" + slug, OP);
        resetDirty();

        listings.unpublish(id, listings.get(id).version(), "SEASON_END", OP);
        assertThat(dirty()).isEqualTo(1);
        assertThat(redirect("/product-" + slug).toPath()).isEqualTo("/product-catalog#" + cat);
        assertThat(redirect("/product-" + slug).kind()).isEqualTo(RedirectKind.AUTO);
        assertThat(redirect("/product-" + slug).createdBy()).isEqualTo(OP);
        assertThat(redirect("/zh/product-" + slug).toPath()).isEqualTo("/zh/product-catalog#" + cat);
        assertThat(redirect(old).toPath()).as("改指类目页，不成链").isEqualTo("/product-catalog#" + cat);
        assertThat(redirect(old).kind()).isEqualTo(RedirectKind.MANUAL);
        assertThat(redirect(old).id()).isEqualTo(manual);
        assertThat(snapshotProblemsAbout(slug, old)).isEmpty();

        listings.publish(id, listings.get(id).version(), OP);
        assertThat(paths())
                .doesNotContain("/product-" + slug, "/zh/product-" + slug)
                .contains(old);
        assertThat(snapshotProblemsAbout(slug, old)).isEmpty();

        // 再下架：同一来源覆盖写，不重复
        listings.unpublish(id, listings.get(id).version(), "SEASON_END", OP);
        assertThat(paths().stream().filter(x -> x.endsWith("/product-" + slug))).hasSize(2);
    }

    @Test
    void blockedProductWritesTheRedirectAsTheSystem() {
        Ref p = newProduct();
        String slug = slug();
        long id = listings.save(draft(p, ref(), slug));
        listings.publish(id, 0, OP);
        publish(blockedEvent(p));
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(listings.get(id).status()).isEqualTo(ListingStatus.UNPUBLISHED));
        assertThat(redirect("/zh/product-" + slug).toPath())
                .isEqualTo("/zh/product-catalog#" + categories.get(b2bCategory).slug());
        assertThat(redirect("/zh/product-" + slug).createdBy()).isZero();
    }

    @Test
    void manualRedirectsAreChecked() {
        String live = slug();
        listings.publish(listings.save(draft(newProduct(), ref(), live)), 0, OP);
        String a = "/a-" + uid(), b = "/b-" + uid();
        for (String[] bad : List.of(
                new String[] {"a", "/x"},
                new String[] {a, "https://example.com/x"},
                new String[] {a + ".html", "/x"},
                new String[] {a + "?q", "/x"},
                new String[] {a, "/x y"})) {
            assertThatThrownBy(() -> redirects.create(bad[0], bad[1], OP))
                    .as(bad[0] + " -> " + bad[1])
                    .satisfies(e -> assertCode(e, B2bError.B2B_REDIRECT_INVALID));
        }
        assertThatThrownBy(() -> redirects.create(a, a + ".html", OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_REDIRECT_LOOP));
        for (String page :
                List.of("/", "/product-catalog", "/product-" + live, "/zh/product-" + live, "/product-ceramic-mug")) {
            assertThatThrownBy(() -> redirects.create(page, "/x", OP))
                    .as(page)
                    .satisfies(e -> assertCode(e, B2bError.B2B_REDIRECT_SHADOWS_PAGE));
        }
        resetDirty();
        long ab = redirects.create(" " + a + " ", b, OP);
        assertThat(dirty()).isEqualTo(1);
        assertThat(redirect(a).toPath()).isEqualTo(b);
        assertThatThrownBy(() -> redirects.create(a, "/y", OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_REDIRECT_TAKEN));
        // 成链（两个方向）与成环
        assertThatThrownBy(() -> redirects.create(b, "/z", OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_REDIRECT_LOOP));
        assertThatThrownBy(() -> redirects.create(b, a, OP)).satisfies(e -> assertCode(e, B2bError.B2B_REDIRECT_LOOP));
        assertThatThrownBy(() -> redirects.create("/c-" + uid(), a + "#top", OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_REDIRECT_LOOP));

        resetDirty();
        redirects.delete(ab, OP);
        assertThat(dirty()).isEqualTo(1);
        assertThat(paths()).doesNotContain(a);
        assertThatThrownBy(() -> redirects.delete(ab, OP)).satisfies(e -> assertCode(e, B2bError.B2B_NOT_FOUND));
        // 删掉后另一方向就不再成链
        redirects.create(b, "/z", OP);
    }

    B2bRedirectView redirect(String from) {
        return redirects.list().stream()
                .filter(r -> r.fromPath().equals(from))
                .findFirst()
                .orElseThrow();
    }

    List<String> paths() {
        return redirects.list().stream().map(B2bRedirectView::fromPath).toList();
    }

    List<String> snapshotProblemsAbout(String slug, String other) {
        return B2bTestAccess.snapshotProblems(ctx).stream()
                .filter(x -> x.contains(slug) || x.contains(other))
                .toList();
    }

    // ---------------------------------------------------------------- 产品封禁与停产

    @Test
    void blockedProductUnpublishes() {
        Ref p = newProduct();
        long id = published(p);
        long draft = listings.save(draft(p, ref(), slug()));
        resetDirty();
        ProductChanged blocked = blockedEvent(p);
        publish(blocked);
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(listings.get(id).status()).isEqualTo(ListingStatus.UNPUBLISHED));
        assertThat(listings.get(id).unpublishReason()).isEqualTo("PRODUCT_BLOCKED");
        assertThat(dirty()).isEqualTo(1);
        // 系统触发：没有操作人
        assertThat(jdbc.sql("SELECT COUNT(*) FROM b2b_publish_request WHERE id = 1 AND requested_by IS NULL")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(listings.get(draft).status()).isEqualTo(ListingStatus.DRAFT);

        // 同一事件重投：不再处理（这里产品实际没有封禁，可以重新发布）
        listings.publish(id, listings.get(id).version(), OP);
        resetDirty();
        publish(blocked);
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(4)).untilAsserted(() -> {
            assertThat(listings.get(id).status()).isEqualTo(ListingStatus.PUBLISHED);
            assertThat(dirty()).isZero();
        });
        // 其他变更不处理
        publish(new ProductChanged(
                DomainEvent.newEventId(),
                String.valueOf(p.productId()),
                Instant.now(),
                p.productId(),
                p.familyId(),
                ProductChangeType.EDITED,
                2,
                null,
                null));
        await().during(Duration.ofSeconds(1))
                .atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(listings.get(id).status()).isEqualTo(ListingStatus.PUBLISHED));
    }

    @Test
    void republishAfterBlockRejected() {
        Ref p = newProduct();
        long id = published(p);
        catalog.blockProduct(p.productId(), "IP complaint", OP);
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(listings.get(id).status()).isEqualTo(ListingStatus.UNPUBLISHED));
        assertThatThrownBy(() -> listings.publish(id, listings.get(id).version(), OP))
                .satisfies(e -> {
                    assertCode(e, B2bError.B2B_LISTING_NOT_PUBLISHABLE);
                    assertThat(reasons(e)).contains("B2B_LISTING_NOT_PUBLISHABLE.productBlocked");
                });
    }

    /** 把产品加进已发布的内容（判定时还没封禁、尚未提交）期间产品被封禁：提交后由监听器下架，不会漏。 */
    @Test
    void productBlockedWhileBeingAddedToPublishedListing() throws Exception {
        Two two = newVariants();
        Ref a = new Ref(two.familyId(), two.first());
        String ref = ref();
        String slug = slug();
        long id = listings.save(command(null, null, a, ref, slug, b2bCategory, fullContent("Pin"), images(1)));
        listings.publish(id, 0, OP);
        int v = listings.get(id).version();
        CountDownLatch saved = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            Future<?> editor = pool.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(st -> {
                listings.save(new SaveListingCommand(
                        id,
                        v,
                        two.familyId(),
                        List.of(two.first(), two.second()),
                        ref,
                        slug,
                        b2bCategory,
                        1,
                        fullContent("Pin"),
                        images(1),
                        OP));
                saved.countDown();
                awaitQuietly(release);
            }));
            assertThat(saved.await(30, TimeUnit.SECONDS)).isTrue();
            catalog.blockProduct(two.second(), "recall", OP);
            Thread.sleep(1500);
            release.countDown();
            editor.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(listings.get(id).status()).isEqualTo(ListingStatus.UNPUBLISHED));
        assertThat(listings.get(id).unpublishReason()).isEqualTo("PRODUCT_BLOCKED");
    }

    /** 发布未提交期间产品被封禁：监听器等发布提交后下架。 */
    @Test
    void productBlockedWhilePublishing() throws Exception {
        Ref p = newProduct();
        long id = listings.save(draft(p, ref(), slug()));
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            Future<?> publisher = pool.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(st -> {
                listings.publish(id, 0, OP);
                done.countDown();
                awaitQuietly(release);
            }));
            assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
            catalog.blockProduct(p.productId(), "recall", OP);
            Thread.sleep(1500);
            release.countDown();
            publisher.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(listings.get(id).status()).isEqualTo(ListingStatus.UNPUBLISHED));
    }

    @Test
    void retiredProductKeepsPublishedAndRaisesTodo() {
        Ref p = newProduct();
        long id = published(p);
        listings.save(draft(p, ref(), slug()));
        long before = retiredTodo();
        catalog.retireProduct(p.productId(), "no longer made", OP);
        assertThat(retiredTodo()).as("only the published listing counts").isEqualTo(before + 1);
        assertThat(listings.get(id).status()).isEqualTo(ListingStatus.PUBLISHED);
        listings.unpublish(id, listings.get(id).version(), "RETIRED", OP);
        assertThat(retiredTodo()).isEqualTo(before);
    }

    // ---------------------------------------------------------------- 辅助

    record Ref(long familyId, long productId) {}

    record Two(long familyId, long first, long second) {}

    static String uid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    static String slug() {
        return "l-" + uid();
    }

    static String ref() {
        return "VS-T-" + uid();
    }

    static Bilingual bi(String en, String zh) {
        return new Bilingual(en, zh);
    }

    static ListingContent fullContent(String titleEn) {
        return content(titleEn, null, null);
    }

    static ListingContent withMoq(int qty) {
        return content("Pin", null, qty);
    }

    static ListingContent contentWithTags(String zh, String en) {
        return content("Pin", new BilingualList(List.of(en), List.of(zh)), null);
    }

    static ListingContent content(String titleEn, BilingualList tags, Integer moqQty) {
        return new ListingContent(
                bi(titleEn, "珐琅徽章"),
                bi("Playful pins.", "俏皮徽章。"),
                bi("Hard enamel pins.", "硬珐琅胸针。"),
                bi("Custom", "可定制"),
                new BilingualList(List.of("Any shape"), List.of("任意造型")),
                tags,
                bi("Events", "活动"),
                List.of(new SpecRow(bi("Material", "材质"), bi("Iron", "铁"))),
                bi("Shape", "造型"),
                null,
                new BilingualList(List.of("Opp bag"), List.of("OPP 袋")),
                null,
                null,
                null,
                null,
                moqQty);
    }

    static List<MediaItem> images(int n) {
        List<MediaItem> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add(new MediaItem("product/2026/11/" + i + ".jpg", bi("Pin " + i, "徽章 " + i)));
        }
        return out;
    }

    static List<MediaItem> key(String objectKey) {
        return List.of(new MediaItem(objectKey, bi("x", "甲")));
    }

    SaveListingCommand draft(Ref p, String ref, String slug) {
        return command(null, null, p, ref, slug, b2bCategory, fullContent("Pin"), images(1));
    }

    static SaveListingCommand command(
            Long id,
            Integer version,
            Ref p,
            String ref,
            String slug,
            long categoryId,
            ListingContent content,
            List<MediaItem> media) {
        return new SaveListingCommand(
                id, version, p.familyId(), List.of(p.productId()), ref, slug, categoryId, 1, content, media, OP);
    }

    CreateListingWithProductCommand withProduct(String requestId, String ref, String slug) {
        return new CreateListingWithProductCommand(
                requestId,
                leaf,
                "B2B product title",
                new SaveListingCommand(
                        null, null, 0, null, ref, slug, b2bCategory, 1, fullContent("Pin"), images(1), OP));
    }

    CreateListingWithProductCommand withProduct(String requestId, long displayCategory, long backendCategory) {
        return new CreateListingWithProductCommand(
                requestId,
                backendCategory,
                "B2B product title",
                new SaveListingCommand(
                        null, null, 0, null, ref(), slug(), displayCategory, 1, fullContent("Pin"), images(1), OP));
    }

    int categoryVersion(long id) {
        return categories.get(id).version();
    }

    SaveB2bCategoryCommand coverEdit(long id, int version, String cover, List<Long> rels) {
        SaveB2bCategoryCommand c = coverEdit(id, version, cover);
        return new SaveB2bCategoryCommand(
                c.id(),
                c.version(),
                c.slug(),
                c.name(),
                c.intro(),
                c.coverKey(),
                c.coverAlt(),
                c.sort(),
                rels,
                c.operatorId());
    }

    long published(Ref p) {
        long id = listings.save(draft(p, ref(), slug()));
        listings.publish(id, 0, OP);
        return id;
    }

    void assertPublishable(ListingContent c) {
        long id = listings.save(command(null, null, newProduct(), ref(), slug(), b2bCategory, c, images(1)));
        assertThat(listings.check(id).reasonKeys()).isEmpty();
    }

    void assertBlocked(ListingContent c) {
        long id = listings.save(command(null, null, newProduct(), ref(), slug(), b2bCategory, c, images(1)));
        assertThat(listings.check(id).reasonKeys()).containsExactly("B2B_LISTING_NOT_PUBLISHABLE.blockedTerm");
    }

    SaveB2bCategoryCommand coverEdit(long id, int version, String cover) {
        CategoryAdminApi.B2bCategoryView c =
                categories.list().stream().filter(x -> x.id() == id).findFirst().orElseThrow();
        return new SaveB2bCategoryCommand(
                id, version, c.slug(), c.name(), c.intro(), cover, bi("Pins", "徽章"), 1, List.of(), OP);
    }

    /** 在 REPEATABLE READ 事务里先取快照，再由另一线程提交 change，然后在原事务里执行 work。 */
    void inStaleSnapshot(Runnable change, Runnable work) {
        TransactionTemplate rr = new TransactionTemplate(txManager);
        rr.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        rr.executeWithoutResult(st -> {
            count("b2b_listing");
            Thread t = Thread.ofVirtual().start(change);
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            work.run();
        });
    }

    long backendCategory(long parent, String name) {
        return catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, parent, name, 1, null, null, null, List.of(), null, null));
    }

    long newB2bCategory() {
        return categories.save(new SaveB2bCategoryCommand(
                null,
                null,
                "c" + uid(),
                bi("Pins", "徽章"),
                bi("Pins.", "徽章。"),
                COVER,
                bi("Pins", "徽章"),
                1,
                List.of(leaf),
                OP));
    }

    long coverlessCategory() {
        return categories.save(new SaveB2bCategoryCommand(
                null, null, "c" + uid(), bi("Pins", "徽章"), bi("Pins.", "徽章。"), null, null, 1, List.of(), OP));
    }

    Ref newProduct() {
        long family = catalog.saveFamily(new CatalogAdminApi.SaveFamilyCommand(
                null, null, leaf, null, "Family " + uid(), null, List.of(), List.of(), OP));
        return new Ref(family, saveProduct(family, List.of()));
    }

    /** 一款两个变体。 */
    Two newVariants() {
        long attr = catalog.saveAttribute(new CatalogAdminApi.SaveAttributeCommand(
                null, "b2b_" + uid(), "Color", AttributeType.VARIANT, InputType.SINGLE, null, List.of("Red", "Blue")));
        List<Long> values = catalog.listAttributes().stream()
                .filter(a -> a.attributeId() == attr)
                .findFirst()
                .orElseThrow()
                .values()
                .stream()
                .map(CatalogAdminApi.AttributeValueView::valueId)
                .toList();
        long family = catalog.saveFamily(new CatalogAdminApi.SaveFamilyCommand(
                null, null, leaf, null, "Family " + uid(), null, List.of(attr), List.of(), OP));
        return new Two(
                family,
                saveProduct(family, List.of(new VariantAttr(attr, values.get(0), null))),
                saveProduct(family, List.of(new VariantAttr(attr, values.get(1), null))));
    }

    long saveProduct(long family, List<VariantAttr> variants) {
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
                        variants,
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

    ProductChanged blockedEvent(Ref p) {
        return new ProductChanged(
                DomainEvent.newEventId(),
                String.valueOf(p.productId()),
                Instant.now(),
                p.productId(),
                p.familyId(),
                ProductChangeType.BLOCKED,
                1,
                null,
                null);
    }

    void publish(ProductChanged e) {
        new TransactionTemplate(txManager).executeWithoutResult(st -> events.publishEvent(e));
    }

    List<Long> ids(B2bListingQuery q) {
        return listings.search(q, new PageQuery(1, 50)).items().stream()
                .map(B2bListingView::id)
                .toList();
    }

    long retiredTodo() {
        String type = "B2B_LISTING_PRODUCT_RETIRED";
        TodoCountApi source =
                todos.stream().filter(t -> t.types().contains(type)).findFirst().orElseThrow();
        Map<String, Long> counts = source.countTodo(TodoScope.OPS, 1L, List.of(type));
        return counts.get(type);
    }

    long count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    void resetDirty() {
        jdbc.sql("UPDATE b2b_publish_request SET dirty = 0, dirty_since = NULL, requested_by = NULL WHERE id = 1")
                .update();
    }

    int dirty() {
        return jdbc.sql("SELECT dirty FROM b2b_publish_request WHERE id = 1")
                .query(Integer.class)
                .single();
    }

    static List<Throwable> race(Callable<?>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        List<Throwable> errors = new ArrayList<>();
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (Callable<?> c : calls) {
                fs.add(pool.submit(c));
            }
            for (Future<?> f : fs) {
                try {
                    f.get(30, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    errors.add(e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return errors;
    }

    static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static void assertCode(Throwable t, B2bError expected) {
        assertThat(t).isInstanceOf(BizException.class);
        assertThat(((BizException) t).code()).isEqualTo(expected.code());
    }

    @SuppressWarnings("unchecked")
    static List<String> reasons(Throwable t) {
        return (List<String>) ((BizException) t).details().get("reasons");
    }
}
