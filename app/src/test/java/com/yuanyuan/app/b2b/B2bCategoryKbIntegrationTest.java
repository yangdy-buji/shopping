package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.B2bCategoryView;
import com.yuanyuan.b2b.api.CategoryAdminApi.SaveB2bCategoryCommand;
import com.yuanyuan.b2b.api.KbAdminApi;
import com.yuanyuan.b2b.api.KbAdminApi.KbArticleView;
import com.yuanyuan.b2b.api.KbAdminApi.SaveKbDraftCommand;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.b2b.application.PublishRequests;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.CatalogAdminApi;
import java.util.List;
import java.util.UUID;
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
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/** B2B 步 1 T2：展示类目与知识库（slug 唯一、乐观锁、叶子绑定、启停保护、草稿与发布分离、违禁词、去抖标记）。 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bCategoryKbIntegrationTest {

    static final long OP = 7001L;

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
    KbAdminApi kb;

    @Autowired
    CatalogAdminApi catalog;

    @Autowired
    PlatformTransactionManager txManager;

    @Autowired
    PublishRequests publishRequests;

    long root;
    long leafA;
    long leafB;

    @BeforeAll
    void catalogTree() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        root = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, 0, "B2B Root " + tag, 1, null, null, null, List.of(), null, null));
        leafA = leaf(root, "B2B Leaf A " + tag);
        leafB = leaf(root, "B2B Leaf B " + tag);
    }

    private long leaf(long parent, String name) {
        return catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, parent, name, 1, null, null, null, List.of(), null, null));
    }

    static String slug() {
        return "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    static Bilingual bi(String en, String zh) {
        return new Bilingual(en, zh);
    }

    SaveB2bCategoryCommand newCategory(String slug, List<Long> ids) {
        return new SaveB2bCategoryCommand(
                null, null, slug, bi("Pins", "徽章"), bi("Enamel pins.", "珐琅徽章。"), null, null, 1, ids, OP);
    }

    static void assertCode(Throwable t, B2bError expected) {
        assertThat(t).isInstanceOf(BizException.class);
        assertThat(((BizException) t).code()).isEqualTo(expected.code());
    }

    @Test
    void slugTakenRejected() {
        String slug = slug();
        categories.save(newCategory(slug, List.of(leafA)));
        assertThatThrownBy(() -> categories.save(newCategory(slug, List.of())))
                .satisfies(e -> assertCode(e, B2bError.B2B_SLUG_TAKEN));
    }

    @Test
    void staleVersionConflicts() {
        long id = categories.save(newCategory(slug(), List.of()));
        B2bCategoryView v0 =
                categories.list().stream().filter(c -> c.id() == id).findFirst().orElseThrow();
        SaveB2bCategoryCommand edit = new SaveB2bCategoryCommand(
                id, v0.version(), v0.slug(), bi("Pins 2", "徽章2"), v0.intro(), null, null, 2, List.of(leafB), OP);
        categories.save(edit);
        B2bCategoryView v1 =
                categories.list().stream().filter(c -> c.id() == id).findFirst().orElseThrow();
        assertThat(v1.version()).isEqualTo(v0.version() + 1);
        assertThat(v1.name().en()).isEqualTo("Pins 2");
        assertThat(v1.categoryIds()).containsExactly(leafB);
        // 用旧版本再改一次
        assertThatThrownBy(() -> categories.save(edit)).satisfies(e -> assertCode(e, B2bError.B2B_CONFLICT));
        assertThatThrownBy(() -> categories.setEnabled(id, v0.version(), false, OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_CONFLICT));
    }

    /** 类目保存后（启用的）直接上站，没有单独的发布：名称、简介、封面替代文本命中违禁词不能保存；启用前再查一次（词表会变）。 */
    @Test
    void blockedTermsInCategoryTexts() {
        String slug = slug();
        for (SaveB2bCategoryCommand bad : List.of(
                category(slug, bi("Our supplier", "徽章"), bi("Pins.", "徽章。"), bi("Pins", "徽章")),
                category(slug, bi("Pins", "徽章"), bi("Pins.", "货源稳定"), bi("Pins", "徽章")),
                category(slug, bi("Pins", "徽章"), bi("Pins.", "徽章。"), bi("Supplier photo", "徽章")))) {
            assertThatThrownBy(() -> categories.save(bad))
                    .as(bad.toString())
                    .satisfies(e -> assertCode(e, B2bError.B2B_CONTENT_BLOCKED));
        }
        long id = categories.save(category(slug, bi("Pins", "徽章"), bi("Pins.", "徽章。"), bi("Pins", "徽章")));
        categories.setEnabled(id, 0, false, OP);
        jdbc.sql("UPDATE b2b_category SET intro = ? WHERE id = ?")
                .params("{\"en\":\"From our supplier\",\"zh\":\"徽章。\"}", id)
                .update();
        assertThatThrownBy(() -> categories.setEnabled(id, 1, true, OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_CONTENT_BLOCKED));
        assertThat(categories.get(id).enabled()).isFalse();
    }

    SaveB2bCategoryCommand category(String slug, Bilingual name, Bilingual intro, Bilingual alt) {
        return new SaveB2bCategoryCommand(null, null, slug, name, intro, "product/1.webp", alt, 1, List.of(), OP);
    }

    @Test
    void onlyLeafCategoryBindable() {
        assertThatThrownBy(() -> categories.save(newCategory(slug(), List.of(root))))
                .satisfies(e -> assertCode(e, B2bError.B2B_NOT_FOUND));
        assertThatThrownBy(() -> categories.save(newCategory(slug(), List.of(leafA, 999_999_999L))))
                .satisfies(e -> assertCode(e, B2bError.B2B_NOT_FOUND));
        long id = categories.save(newCategory(slug(), List.of(leafA, leafB)));
        assertThat(categories.list().stream()
                        .filter(c -> c.id() == id)
                        .findFirst()
                        .orElseThrow()
                        .categoryIds())
                .containsExactlyInAnyOrder(leafA, leafB);
    }

    @Test
    void disableCategoryWithPublishedListingRejected() {
        long id = categories.save(newCategory(slug(), List.of()));
        long listingId = Math.abs(UUID.randomUUID().getMostSignificantBits() % 1_000_000_000L) + 1;
        jdbc.sql("INSERT INTO b2b_listing (id, family_id, ref_no, slug, category_id, sort, content, status, version,"
                        + " created_at, updated_at) VALUES (?, 1, ?, ?, ?, 0, '{}', 'PUBLISHED', 0, UTC_TIMESTAMP(3),"
                        + " UTC_TIMESTAMP(3))")
                .params(listingId, "R" + listingId, slug(), id)
                .update();
        int version = categories.list().stream()
                .filter(c -> c.id() == id)
                .findFirst()
                .orElseThrow()
                .version();
        assertThatThrownBy(() -> categories.setEnabled(id, version, false, OP))
                .satisfies(e -> assertCode(e, B2bError.B2B_CATEGORY_IN_USE));
        // 下架后可以停用
        jdbc.sql("UPDATE b2b_listing SET status = 'UNPUBLISHED' WHERE id = ?")
                .param(listingId)
                .update();
        categories.setEnabled(id, version, false, OP);
        assertThat(categories.list().stream()
                        .filter(c -> c.id() == id)
                        .findFirst()
                        .orElseThrow()
                        .enabled())
                .isFalse();
    }

    @Test
    void draftDoesNotReplacePublished() {
        long a = kb.saveDraft(new SaveKbDraftCommand(
                null, "c" + slug(), KbCategory.PROCESS, 1, bi("Ordering", "下单流程"), bi("Step one.", "步骤一。"), OP));
        kb.publish(a, OP);
        long same = kb.saveDraft(new SaveKbDraftCommand(
                a, null, KbCategory.PROCESS, 1, bi("Ordering v2", "下单流程2"), bi("Step one, revised.", "步骤一（改）。"), OP));
        assertThat(same).isEqualTo(a);
        KbArticleView v = kb.get(a);
        assertThat(v.published().versionNo()).isEqualTo(1);
        assertThat(v.published().title().en()).isEqualTo("Ordering");
        assertThat(v.published().status()).isEqualTo("PUBLISHED");
        assertThat(v.latest().versionNo()).isEqualTo(2);
        assertThat(v.latest().status()).isEqualTo("DRAFT");
        // 再存草稿更新同一个草稿，不再新增版本
        kb.saveDraft(new SaveKbDraftCommand(
                a, null, KbCategory.PROCESS, 1, bi("Ordering v2b", "下单流程2b"), bi("Again.", "再改。"), OP));
        assertThat(kb.get(a).latest().versionNo()).isEqualTo(2);
        assertThat(kb.get(a).latest().title().en()).isEqualTo("Ordering v2b");
        // 发布 v2：指针移动，v1 行不变
        kb.publish(a, OP);
        assertThat(kb.get(a).published().versionNo()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT status FROM b2b_kb_version WHERE article_id = ? AND version_no = 1")
                        .param(a)
                        .query(String.class)
                        .single())
                .isEqualTo("PUBLISHED");
        assertThat(kb.list(KbCategory.PROCESS)).extracting(KbArticleView::id).contains(a);
        assertThat(kb.list(KbCategory.FAQ)).extracting(KbArticleView::id).doesNotContain(a);
    }

    @Test
    void publishRequiresBothLanguages() {
        long a = kb.saveDraft(
                new SaveKbDraftCommand(null, "c" + slug(), KbCategory.FAQ, 1, bi("Title", ""), bi("Body", "正文"), OP));
        assertThatThrownBy(() -> kb.publish(a, OP)).satisfies(e -> assertCode(e, B2bError.B2B_LISTING_NOT_PUBLISHABLE));
        assertThat(kb.get(a).published()).isNull();
    }

    @Test
    void kbBlockedTermRejectedOnPublish() {
        long a = kb.saveDraft(new SaveKbDraftCommand(
                null,
                "c" + slug(),
                KbCategory.COMPANY,
                1,
                bi("About", "关于"),
                bi("We work with a trusted supplier.", "我们有稳定的合作方。"),
                OP));
        assertThatThrownBy(() -> kb.publish(a, OP)).satisfies(e -> assertCode(e, B2bError.B2B_CONTENT_BLOCKED));
        assertThat(kb.get(a).published()).isNull();
    }

    @Test
    void duplicateKbCodeRejected() {
        String code = "c" + slug();
        kb.saveDraft(new SaveKbDraftCommand(null, code, KbCategory.TERMS, 1, bi("T", "T"), bi("B", "B"), OP));
        assertThatThrownBy(() -> kb.saveDraft(
                        new SaveKbDraftCommand(null, code, KbCategory.TERMS, 1, bi("T", "T"), bi("B", "B"), OP)))
                .satisfies(e -> assertCode(e, B2bError.B2B_SLUG_TAKEN));
    }

    @Test
    void writeMarksDirty() {
        jdbc.sql("UPDATE b2b_publish_request SET dirty = 0, dirty_since = NULL, requested_by = NULL WHERE id = 1")
                .update();
        categories.save(newCategory(slug(), List.of()));
        var first = jdbc.sql("SELECT dirty, dirty_since, requested_by FROM b2b_publish_request WHERE id = 1")
                .query((rs, n) -> new Object[] {rs.getInt(1), rs.getTimestamp(2), rs.getLong(3)})
                .single();
        assertThat(first[0]).isEqualTo(1);
        assertThat(first[1]).isNotNull();
        assertThat(first[2]).isEqualTo(OP);
        // 第二次写：dirty_since 保持最早时间，requested_by 换成最近的人
        kb.saveDraft(
                new SaveKbDraftCommand(null, "c" + slug(), KbCategory.SAMPLE, 1, bi("S", "S"), bi("B", "B"), OP + 1));
        var second = jdbc.sql("SELECT dirty, dirty_since, requested_by FROM b2b_publish_request WHERE id = 1")
                .query((rs, n) -> new Object[] {rs.getInt(1), rs.getTimestamp(2), rs.getLong(3)})
                .single();
        assertThat(second[1]).isEqualTo(first[1]);
        assertThat(second[2]).isEqualTo(OP + 1);
    }

    @Test
    void coverKeyMustBeAPublicImage() {
        for (String bad : List.of("aftersale/1/2.jpg", "product/1.gif", "https://x.test/product/1.jpg")) {
            assertThatThrownBy(() -> categories.save(new SaveB2bCategoryCommand(
                            null, null, slug(), bi("Pins", "徽章"), bi("x", "甲"), bad, bi("x", "甲"), 1, List.of(), OP)))
                    .as(bad)
                    .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("COMMON_INVALID_ARGUMENT"));
        }
        assertThat(categories.save(new SaveB2bCategoryCommand(
                        null,
                        null,
                        slug(),
                        bi("Pins", "徽章"),
                        bi("x", "甲"),
                        "product/1.webp",
                        bi("x", "甲"),
                        1,
                        List.of(),
                        OP)))
                .isPositive();
    }

    @Test
    void categorySlugLongerThanColumnRejected() {
        assertThatThrownBy(() -> categories.save(newCategory("a".repeat(65), List.of())))
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("COMMON_INVALID_ARGUMENT"));
        categories.save(newCategory("b".repeat(64), List.of()));
    }

    /** 另一个事务先改了草稿还没提交：发布要等它，之后校验的是改后的内容（违禁词被拦），不会发布没校验过的内容。 */
    @Test
    void publishValidatesTheContentThatGetsPublished() throws Exception {
        long a = kb.saveDraft(new SaveKbDraftCommand(
                null, "c" + slug(), KbCategory.COMPANY, 1, bi("About", "关于"), bi("Clean text.", "干净的正文。"), OP));
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer = pool.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(st -> {
                kb.saveDraft(new SaveKbDraftCommand(
                        a, null, KbCategory.COMPANY, 1, bi("About", "关于"), bi("A trusted supplier.", "合作方。"), OP));
                held.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            Future<?> publisher = pool.submit(() -> kb.publish(a, OP));
            Thread.sleep(700);
            assertThat(publisher.isDone()).as("publish waits for the row lock").isFalse();
            release.countDown();
            writer.get(30, TimeUnit.SECONDS);
            assertThatThrownBy(() -> publisher.get(30, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .satisfies(e -> assertCode(e.getCause(), B2bError.B2B_CONTENT_BLOCKED));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(kb.get(a).published()).isNull();
    }

    @Test
    void markDirtyRollsBackWithTheWriter() {
        jdbc.sql("UPDATE b2b_publish_request SET dirty = 0, dirty_since = NULL, requested_by = NULL WHERE id = 1")
                .update();
        assertThatThrownBy(() -> new TransactionTemplate(txManager).executeWithoutResult(st -> {
                    publishRequests.markDirty(OP);
                    throw new IllegalStateException("boom");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.sql("SELECT dirty FROM b2b_publish_request WHERE id = 1")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    /** 停用类目先锁类目行：别的事务持有该行锁时（如发布展示内容），停用要等它提交。 */
    @Test
    void disableWaitsForCategoryRowLock() throws Exception {
        long id = categories.save(newCategory(slug(), List.of()));
        int version = categories.list().stream()
                .filter(c -> c.id() == id)
                .findFirst()
                .orElseThrow()
                .version();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> holder = pool.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(st -> {
                jdbc.sql("SELECT id FROM b2b_category WHERE id = ? FOR UPDATE")
                        .param(id)
                        .query(Long.class)
                        .single();
                held.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            Future<?> disabler = pool.submit(() -> categories.setEnabled(id, version, false, OP));
            Thread.sleep(700);
            assertThat(disabler.isDone()).isFalse();
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            disabler.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
