package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.b2b.api.ListingImportApi.ImportCategory;
import com.yuanyuan.b2b.api.ListingImportApi.ImportCounts;
import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.api.ListingImportApi.ImportProduct;
import com.yuanyuan.b2b.api.ListingImportApi.ImportReport;
import com.yuanyuan.b2b.api.ListingImportApi.ImportRequest;
import com.yuanyuan.b2b.api.ListingImportApi.ImportTodo;
import com.yuanyuan.b2b.api.ListingImportApi.ImportTradeInfo;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/**
 * 站点商品导入的请求与响应（设计 22-B2B 贸易站 §4.4）。只声明站点展示字段：JSON 里多出来的字段（价格、货源链接、供应商……）
 * 一律不读取。输入有界，超出 400；字符串的业务长度（参考编号 32、slug 80 等）在导入器里判定，进待补清单而不是整批失败。
 */
final class B2bImportDtos {

    private B2bImportDtos() {}

    record B2bImportRequest(
            @NotNull @Size(max = 50) List<@Valid B2bImportCategory> categories,
            @NotNull @Size(max = 300) List<@Valid B2bImportProduct> products,
            @Valid B2bImportTradeInfo tradeInfo) {

        ImportRequest toApi() {
            return new ImportRequest(
                    categories.stream().map(B2bImportCategory::toApi).toList(),
                    products.stream().map(B2bImportProduct::toApi).toList(),
                    tradeInfo == null ? null : tradeInfo.toApi());
        }
    }

    record B2bImportCategory(
            @NotNull @Size(max = 64) String id,
            int sort,
            @Size(max = 200) String labelEn,
            @Size(max = 200) String labelZh,
            @Size(max = 2000) String introEn,
            @Size(max = 2000) String introZh,
            @NotNull @Size(max = 300) List<@Size(max = 64) String> items,
            @Valid B2bImportImage cover,
            @Size(max = 255) String coverAltEn,
            @Size(max = 255) String coverAltZh) {

        ImportCategory toApi() {
            return new ImportCategory(
                    id,
                    sort,
                    labelEn,
                    labelZh,
                    introEn,
                    introZh,
                    items,
                    cover == null ? null : cover.toApi(),
                    coverAltEn,
                    coverAltZh);
        }
    }

    record B2bImportImage(
            @NotNull @Pattern(regexp = "[0-9a-f]{64}") String sha256,
            @NotNull @Size(max = 255) String key) {

        ImportImage toApi() {
            return new ImportImage(sha256, key);
        }
    }

    record B2bImportProduct(
            @NotNull @Size(max = 64) String id,
            @NotNull @Size(max = 160) String page,
            @Size(max = 64) String image,
            @NotNull @Size(max = 64) String ref,
            @Size(max = 500) String titleEn,
            @Size(max = 500) String titleZh,
            @Size(max = 2000) String shortEn,
            @Size(max = 2000) String shortZh,
            @Size(max = 200) String badgeEn,
            @Size(max = 200) String badgeZh,
            @Size(max = 50) List<@Size(max = 500) String> tagsEn,
            @Size(max = 50) List<@Size(max = 500) String> tagsZh,
            @Size(max = 20000) String descEn,
            @Size(max = 20000) String descZh,
            @Size(max = 50) List<@Size(max = 1000) String> highlightsEn,
            @Size(max = 50) List<@Size(max = 1000) String> highlightsZh,
            @Size(max = 2000) String customEn,
            @Size(max = 2000) String customZh,
            @Size(max = 2000) String useEn,
            @Size(max = 2000) String useZh,
            @Size(max = 100) List<@Size(max = 10) List<@Size(max = 1000) String>> specsEn,
            @Size(max = 100) List<@Size(max = 10) List<@Size(max = 1000) String>> specsZh,
            @Size(max = 50) List<@Size(max = 1000) String> customOptsEn,
            @Size(max = 50) List<@Size(max = 1000) String> customOptsZh,
            @Size(max = 20) List<@Valid B2bImportImage> images) {

        ImportProduct toApi() {
            return new ImportProduct(
                    id,
                    page,
                    image,
                    ref,
                    titleEn,
                    titleZh,
                    shortEn,
                    shortZh,
                    badgeEn,
                    badgeZh,
                    tagsEn,
                    tagsZh,
                    descEn,
                    descZh,
                    highlightsEn,
                    highlightsZh,
                    customEn,
                    customZh,
                    useEn,
                    useZh,
                    specsEn,
                    specsZh,
                    customOptsEn,
                    customOptsZh,
                    images == null
                            ? List.of()
                            : images.stream().map(B2bImportImage::toApi).toList());
        }
    }

    record B2bImportTradeInfo(
            @Size(max = 5000) String noteEn,
            @Size(max = 5000) String noteZh,
            @Size(max = 50) List<@Size(max = 2000) String> packEn,
            @Size(max = 50) List<@Size(max = 2000) String> packZh,
            @Size(max = 50) List<@Size(max = 2000) String> termsEn,
            @Size(max = 50) List<@Size(max = 2000) String> termsZh,
            @Size(max = 50) List<@Size(max = 2000) String> flowEn,
            @Size(max = 50) List<@Size(max = 2000) String> flowZh,
            @Size(max = 100) List<@Size(max = 10) List<@Size(max = 5000) String>> faqEn,
            @Size(max = 100) List<@Size(max = 10) List<@Size(max = 5000) String>> faqZh) {

        ImportTradeInfo toApi() {
            return new ImportTradeInfo(noteEn, noteZh, packEn, packZh, termsEn, termsZh, flowEn, flowZh, faqEn, faqZh);
        }
    }

    /** 导入报告：商品 created / updated / unchanged；categories、kb 分别是展示类目与知识库文章的统计；todos 是没导入或要人补的事项。 */
    record B2bImportReport(
            int created,
            int updated,
            int unchanged,
            List<B2bImportTodo> todos,
            B2bImportCounts categories,
            B2bImportCounts kb) {

        static B2bImportReport of(ImportReport r) {
            return new B2bImportReport(
                    r.created(),
                    r.updated(),
                    r.unchanged(),
                    r.todos().stream().map(B2bImportTodo::of).toList(),
                    B2bImportCounts.of(r.categories()),
                    B2bImportCounts.of(r.kb()));
        }
    }

    record B2bImportCounts(int created, int updated, int unchanged) {
        static B2bImportCounts of(ImportCounts c) {
            return new B2bImportCounts(c.created(), c.updated(), c.unchanged());
        }
    }

    /** refNo 是商品参考编号、类目 slug 或知识库文章编码；field 是出问题的部分。 */
    record B2bImportTodo(String refNo, String field, String note) {
        static B2bImportTodo of(ImportTodo t) {
            return new B2bImportTodo(t.refNo(), t.field(), t.note());
        }
    }

    record B2bImportKnownImagesRequest(
            @NotNull @Size(max = 2000) List<@Pattern(regexp = "[0-9a-f]{64}") String> sha256s) {}

    /** sha256 → 已上传的对象键（只含导入过的）。 */
    record B2bImportKnownImages(Map<String, String> keys) {}
}
