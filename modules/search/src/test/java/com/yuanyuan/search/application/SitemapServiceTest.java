package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.search.api.CmsPageApi;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForIndex;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.infrastructure.SitemapEntryMapper;
import com.yuanyuan.search.infrastructure.SitemapEntryRow;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class SitemapServiceTest {

    final SitemapEntryMapper entries = mock(SitemapEntryMapper.class);
    final SearchCatalogSource source = mock(SearchCatalogSource.class);
    final FeatureFlags flags = mock(FeatureFlags.class);
    final ObjectStorage storage = mock(ObjectStorage.class);
    final CmsPageApi cmsPages = mock(CmsPageApi.class);

    @SuppressWarnings("unchecked")
    final ObjectProvider<ObjectStorage> provider = mock(ObjectProvider.class);

    SitemapService service() {
        when(provider.getIfAvailable()).thenReturn(storage);
        return new SitemapService(entries, source, flags, provider, cmsPages, Clock.systemUTC(), "https://www.x.com/");
    }

    static OfferForIndex offer(boolean gift, boolean searchable) {
        return new OfferForIndex(1, 1, gift, searchable, false, null, List.of(), false, null);
    }

    static ProductForIndex product(String status, String type, OfferForIndex... offers) {
        return new ProductForIndex(
                7,
                70,
                status,
                type,
                "t",
                "steel-mug",
                null,
                null,
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(offers));
    }

    @Test
    void desiredStateFollowsTheDesign() {
        assertThat(SitemapService.desired(List.of(product("ACTIVE", "GOODS", offer(false, true)))))
                .isEqualTo(new SitemapService.Desired("ACTIVE", "steel-mug"));
        // 停产保留、封禁与全部下架移除、不可搜索与赠品专用移除、服务类不收录
        assertThat(SitemapService.desired(List.of(product("RETIRED", "GOODS"))))
                .isEqualTo(new SitemapService.Desired("RETIRED", "steel-mug"));
        assertThat(SitemapService.desired(List.of(product("BLOCKED", "GOODS", offer(false, true)))))
                .isNull();
        assertThat(SitemapService.desired(List.of(product("ACTIVE", "GOODS")))).isNull();
        assertThat(SitemapService.desired(List.of(product("ACTIVE", "GOODS", offer(false, false)))))
                .isNull();
        assertThat(SitemapService.desired(List.of(product("ACTIVE", "GOODS", offer(true, true)))))
                .isNull();
        assertThat(SitemapService.desired(List.of(product("RETIRED", "SERVICE"))))
                .isNull();
        // 同款有一个可售变体就收录
        assertThat(SitemapService.desired(
                                List.of(product("RETIRED", "GOODS"), product("ACTIVE", "GOODS", offer(false, true))))
                        .state())
                .isEqualTo("ACTIVE");
    }

    @Test
    void eventRemovesBlockedAndKeepsRetired() {
        SitemapEntryRow row = new SitemapEntryRow();
        row.familyId = 70L;
        row.slug = "steel-mug";
        row.state = "ACTIVE";
        when(entries.selectById(anyLong())).thenReturn(row);
        when(source.getProductsForIndex(any())).thenReturn(List.of(product("BLOCKED", "GOODS")));
        service().onProduct(7, false);
        verify(entries).deleteById(70L);

        when(source.getProductsForIndex(any())).thenReturn(List.of(product("RETIRED", "GOODS")));
        service().onProduct(7, false);
        verify(entries).update(any(), any());
    }

    @Test
    void retiredFamilyNotInSitemapIsNotAdded() {
        when(entries.selectById(anyLong())).thenReturn(null);
        when(source.getProductsForIndex(any())).thenReturn(List.of(product("RETIRED", "GOODS")));
        service().onProduct(7, false);
        verify(entries, never()).insert(any(SitemapEntryRow.class));
    }

    @Test
    void lastmodOnlyChangesOnContentOrStateChange() {
        SitemapEntryRow row = new SitemapEntryRow();
        row.familyId = 70L;
        row.slug = "steel-mug";
        row.state = "ACTIVE";
        when(entries.selectById(anyLong())).thenReturn(row);
        when(source.getProductsForIndex(any())).thenReturn(List.of(product("ACTIVE", "GOODS", offer(false, true))));
        service().onProduct(7, false);
        verify(entries, never()).update(any(), any());
        service().onProduct(7, true);
        verify(entries).update(any(), any());
    }

    @Test
    void generatesFilesWithAbsoluteUrlsAndIndexLast() {
        SitemapEntryRow row = new SitemapEntryRow();
        row.familyId = 70L;
        row.slug = "steel-mug";
        row.state = "ACTIVE";
        row.lastmod = LocalDateTime.parse("2026-11-04T00:00:00");
        when(entries.selectCount(any())).thenReturn(1L);
        when(entries.selectList(any())).thenReturn(List.of(row));
        when(source.frontendCategories())
                .thenReturn(List.of(
                        new SearchCatalogSource.FrontendCategory(1, null, "Kitchen", "kitchen", null, 1, List.of(10L)),
                        new SearchCatalogSource.FrontendCategory(2, null, "Empty", "empty", null, 2, List.of(20L))));
        when(source.searchCandidates(any(), eq(java.util.Set.of(10L)), eq(1))).thenReturn(List.of(7L));
        when(source.searchCandidates(any(), eq(java.util.Set.of(20L)), eq(1))).thenReturn(List.of());
        when(flags.isOn(SitemapService.LEGAL_PAGES_FLAG)).thenReturn(false);

        SitemapService s = service();
        s.generate();

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> bodies = ArgumentCaptor.forClass(byte[].class);
        verify(storage, times(4)).put(keys.capture(), eq("application/xml"), bodies.capture());
        assertThat(keys.getAllValues())
                .containsExactly(
                        "sitemap/products-1.xml", "sitemap/categories.xml", "sitemap/pages.xml", "sitemap/index.xml");
        assertThat(new String(bodies.getAllValues().get(0), StandardCharsets.UTF_8))
                .contains("<loc>https://www.x.com/p/steel-mug-70</loc><lastmod>2026-11-04T00:00:00Z</lastmod>");
        assertThat(new String(bodies.getAllValues().get(1), StandardCharsets.UTF_8))
                .contains("https://www.x.com/c/kitchen-1")
                .doesNotContain("empty");
        assertThat(new String(bodies.getAllValues().get(2), StandardCharsets.UTF_8))
                .contains("<loc>https://www.x.com/</loc>")
                .doesNotContain("policies");
        // 子 sitemap 在根路径（sitemap 协议：只能收录所在路径之下的 URL）
        assertThat(new String(bodies.getAllValues().get(3), StandardCharsets.UTF_8))
                .contains("<loc>https://www.x.com/sitemap-products-1.xml</loc>");

        // 内容没变不重写
        s.generate();
        verify(storage, times(4)).put(anyString(), anyString(), any());
    }

    @Test
    void legalPagesFollowTheFlag() {
        when(flags.isOn(SitemapService.LEGAL_PAGES_FLAG)).thenReturn(true);
        assertThat(service().pageUrls())
                .extracting(com.yuanyuan.search.domain.SitemapXml.Url::loc)
                .contains("https://www.x.com/policies/terms", "https://www.x.com/contact");
    }

    @Test
    void helpPagesAreListedRegardlessOfTheLegalFlag() {
        Instant updated = Instant.parse("2026-11-01T00:00:00Z");
        when(flags.isOn(SitemapService.LEGAL_PAGES_FLAG)).thenReturn(false);
        when(cmsPages.listHelpPages())
                .thenReturn(List.of(new CmsPageApi.HelpPageSummary("track-your-order", "Track", "Orders", updated)));
        assertThat(service().pageUrls())
                .containsExactly(
                        new com.yuanyuan.search.domain.SitemapXml.Url("https://www.x.com/", null),
                        new com.yuanyuan.search.domain.SitemapXml.Url("https://www.x.com/help", null),
                        new com.yuanyuan.search.domain.SitemapXml.Url(
                                "https://www.x.com/help/track-your-order", updated));
    }

    @Test
    void fileNameIsWhitelisted() {
        when(storage.get(anyString(), anyLong())).thenReturn(Optional.of(new byte[] {1}));
        SitemapService s = service();
        assertThat(s.file("index")).isPresent();
        assertThat(s.file("products-12")).isPresent();
        assertThat(s.file("../secret")).isEmpty();
        assertThat(s.file("products-")).isEmpty();
        assertThat(s.file(null)).isEmpty();
    }

    @Test
    void reconcileAddsMissingAndRechecksUnseen() {
        when(source.listIndexableProductIds(any(), any(Integer.class))).thenReturn(new CursorPage<>(List.of(7L), null));
        when(source.getProductsForIndex(any())).thenReturn(List.of(product("ACTIVE", "GOODS", offer(false, true))));
        when(entries.selectByIds(any())).thenReturn(List.of());
        SitemapEntryRow stale = new SitemapEntryRow();
        stale.familyId = 99L;
        stale.slug = "gone";
        stale.state = "ACTIVE";
        when(entries.selectList(any())).thenReturn(List.of(stale));
        when(entries.selectById(99L)).thenReturn(stale);
        when(source.productIdsOfFamily(99L)).thenReturn(List.of());
        service().reconcile();
        verify(entries).insert(any(SitemapEntryRow.class));
        // 表里有、这轮没看到、产品也查不到：移除
        verify(entries).deleteById(99L);
    }
}
