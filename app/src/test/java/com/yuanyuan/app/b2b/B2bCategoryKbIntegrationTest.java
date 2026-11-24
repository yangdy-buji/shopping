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
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.CatalogAdminApi;
import java.util.List;
import java.util.UUID;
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
}
