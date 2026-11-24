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
 * 一律不读取。这里只设宽松的防滥用上限（超出 400）；每个商品的业务限制（参考编号 32、slug 80、标题 255、图片 8 张、必填项等）一律由导入器判定，进待补清单、不让整批失败。
 */
final class B2bImportDtos {

    private B2bImportDtos() {}

    private static <T> List<T> list(List<T> in) {
        return in == null ? List.of() : in;
    }

    record B2bImportRequest(
            @Size(max = 200) List<@Valid B2bImportCategory> categories,
            @Size(max = 1000) List<@Valid B2bImportProduct> products,
            @Valid B2bImportTradeInfo tradeInfo) {

        ImportRequest toApi() {
            return new ImportRequest(
                    list(categories).stream().map(B2bImportCategory::toApi).toList(),
                    list(products).stream().map(B2bImportProduct::toApi).toList(),
                    tradeInfo == null ? null : tradeInfo.toApi());
        }
    }

    record B2bImportCategory(
            @Size(max = 1000) String id,
            int sort,
            @Size(max = 100000) String labelEn,
            @Size(max = 100000) String labelZh,
            @Size(max = 100000) String introEn,
            @Size(max = 100000) String introZh,
            @Size(max = 1000) List<@Size(max = 1000) String> items,
            @Valid B2bImportImage cover,
            @Size(max = 100000) String coverAltEn,
            @Size(max = 100000) String coverAltZh) {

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
            @Size(max = 1000) String sha256,
            @Size(max = 1000) String key) {

        ImportImage toApi() {
            return new ImportImage(sha256, key);
        }
    }

    record B2bImportProduct(
            @Size(max = 1000) String id,
            @Size(max = 1000) String page,
            @Size(max = 1000) String image,
            @Size(max = 1000) String ref,
            @Size(max = 100000) String titleEn,
            @Size(max = 100000) String titleZh,
            @Size(max = 100000) String shortEn,
            @Size(max = 100000) String shortZh,
            @Size(max = 100000) String badgeEn,
            @Size(max = 100000) String badgeZh,
            @Size(max = 1000) List<@Size(max = 100000) String> tagsEn,
            @Size(max = 1000) List<@Size(max = 100000) String> tagsZh,
            @Size(max = 100000) String descEn,
            @Size(max = 100000) String descZh,
            @Size(max = 1000) List<@Size(max = 100000) String> highlightsEn,
            @Size(max = 1000) List<@Size(max = 100000) String> highlightsZh,
            @Size(max = 100000) String customEn,
            @Size(max = 100000) String customZh,
            @Size(max = 100000) String useEn,
            @Size(max = 100000) String useZh,
            @Size(max = 1000) List<@Size(max = 100) List<@Size(max = 100000) String>> specsEn,
            @Size(max = 1000) List<@Size(max = 100) List<@Size(max = 100000) String>> specsZh,
            @Size(max = 1000) List<@Size(max = 100000) String> customOptsEn,
            @Size(max = 1000) List<@Size(max = 100000) String> customOptsZh,
            @Size(max = 100) List<@Valid B2bImportImage> images) {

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
            @Size(max = 100000) String noteEn,
            @Size(max = 100000) String noteZh,
            @Size(max = 1000) List<@Size(max = 100000) String> packEn,
            @Size(max = 1000) List<@Size(max = 100000) String> packZh,
            @Size(max = 1000) List<@Size(max = 100000) String> termsEn,
            @Size(max = 1000) List<@Size(max = 100000) String> termsZh,
            @Size(max = 1000) List<@Size(max = 100000) String> flowEn,
            @Size(max = 1000) List<@Size(max = 100000) String> flowZh,
            @Size(max = 1000) List<@Size(max = 100) List<@Size(max = 100000) String>> faqEn,
            @Size(max = 1000) List<@Size(max = 100) List<@Size(max = 100000) String>> faqZh) {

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

        static B2bImportReport of(ImportReport r, B2bAdminSupport support) {
            return new B2bImportReport(
                    r.created(),
                    r.updated(),
                    r.unchanged(),
                    r.todos().stream().map(t -> B2bImportTodo.of(t, support)).toList(),
                    B2bImportCounts.of(r.categories()),
                    B2bImportCounts.of(r.kb()));
        }
    }

    record B2bImportCounts(int created, int updated, int unchanged) {
        static B2bImportCounts of(ImportCounts c) {
            return new B2bImportCounts(c.created(), c.updated(), c.unchanged());
        }
    }

    /** refNo 是商品参考编号、类目 slug 或知识库文章编码；field 是出问题的部分；code 是稳定的事项编码，note 按请求语言的文案。 */
    record B2bImportTodo(String refNo, String field, String code, String note) {
        static B2bImportTodo of(ImportTodo t, B2bAdminSupport support) {
            return new B2bImportTodo(t.refNo(), t.field(), t.code(), support.importTodoText(t.code(), t.args()));
        }
    }

    record B2bImportKnownImagesRequest(
            @NotNull @Size(max = 2000) List<@Pattern(regexp = "[0-9a-f]{64}") String> sha256s) {}

    /** sha256 → 已上传的对象键（只含导入过的）。 */
    record B2bImportKnownImages(Map<String, String> keys) {}
}
