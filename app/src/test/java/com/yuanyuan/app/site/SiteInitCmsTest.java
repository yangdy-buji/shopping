package com.yuanyuan.app.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.app.site.SiteInitCms.Action;
import com.yuanyuan.app.site.SiteInitCms.Content;
import com.yuanyuan.search.api.CmsPageApi.CmsPageAdminView;
import com.yuanyuan.search.api.CmsPageApi.CmsPageDetailView;
import com.yuanyuan.search.api.CmsPageApi.CmsPageVersionView;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** site-init 发布 CMS 中文页面的判定（C5-2c，cn-#52）。 */
class SiteInitCmsTest {

    private static final Content ZH = new Content("returns", "POLICY", "退货政策", "政策", 20, "<p>七天无理由</p>");

    private static CmsPageAdminView page(Integer liveNo, String category, int sort) {
        return new CmsPageAdminView(
                1, "returns", "POLICY", "t", category, sort, "PUBLISHED", 3, liveNo, null, null, Instant.EPOCH);
    }

    private static CmsPageVersionView version(int no, String title, String body, String summary, Long by) {
        return new CmsPageVersionView(
                no, title, body, summary, false, "PUBLISHED", Instant.EPOCH, by, Instant.EPOCH, Instant.EPOCH);
    }

    private static Optional<CmsPageDetailView> detail(int liveNo, CmsPageVersionView... versions) {
        return Optional.of(new CmsPageDetailView(page(liveNo, "政策", 20), List.of(versions)));
    }

    @Test
    void missingPageIsCreated() {
        assertThat(SiteInitCms.decide(ZH, Optional.empty())).isEqualTo(Action.CREATE);
    }

    @Test
    void liveVersionEqualToFileIsLeftAlone() {
        assertThat(SiteInitCms.decide(ZH, detail(2, version(2, "退货政策", "<p>七天无理由</p>", ZH.summary(), 0L))))
                .isEqualTo(Action.NONE);
    }

    @Test
    void seededEnglishVersionIsReplacedWithChinese() {
        assertThat(SiteInitCms.decide(ZH, detail(1, version(1, "Returns", "<p>30 days</p>", "Initial version", 0L))))
                .isEqualTo(Action.PUBLISH);
    }

    @Test
    void laterEnglishMigrationVersionIsReplacedAgain() {
        assertThat(SiteInitCms.decide(
                        ZH,
                        detail(
                                3,
                                version(2, "退货政策", "<p>七天无理由</p>", ZH.summary(), 0L),
                                version(3, "Returns", "<p>v2</p>", "Shipping v2", 0L))))
                .isEqualTo(Action.PUBLISH);
    }

    @Test
    void staffEditAfterSiteInitIsKeptUntilFileChanges() {
        Optional<CmsPageDetailView> d = detail(
                3,
                version(2, "退货政策", "<p>七天无理由</p>", ZH.summary(), 0L),
                version(3, "退货政策", "<p>运营改过</p>", "运营修改", 42L));
        assertThat(SiteInitCms.decide(ZH, d)).isEqualTo(Action.KEEP_STAFF_EDIT);
        Content changed = new Content("returns", "POLICY", "退货政策", "政策", 20, "<p>新版七天无理由</p>");
        assertThat(SiteInitCms.decide(changed, d)).isEqualTo(Action.PUBLISH);
    }

    @Test
    void metaComparedOnlyWhenConfigured() {
        assertThat(SiteInitCms.metaDiffers(ZH, page(1, "政策", 20))).isFalse();
        assertThat(SiteInitCms.metaDiffers(ZH, page(1, "Policies", 20))).isTrue();
        assertThat(SiteInitCms.metaDiffers(ZH, page(1, "政策", 5))).isTrue();
        Content noMeta = new Content("returns", "POLICY", "退货政策", null, null, "<p>x</p>");
        assertThat(SiteInitCms.metaDiffers(noMeta, page(1, "Policies", 5))).isFalse();
    }

    @Test
    void digestDependsOnTitleAndBody() {
        assertThat(ZH.summary())
                .startsWith(SiteInitCms.SUMMARY_PREFIX)
                .hasSize(SiteInitCms.SUMMARY_PREFIX.length() + 12);
        assertThat(new Content("returns", "POLICY", "退货", "政策", 20, ZH.body()).digest())
                .isNotEqualTo(ZH.digest());
    }
}
