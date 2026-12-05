package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.b2b.api.ProductTradeAdminApi.ImportedTrade;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetCategory;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetListing;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetProduct;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SpecSheetReport;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SpecSheetRequest;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bBilingual;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingContent;
import com.yuanyuan.web.admin.b2b.B2bImportDtos.B2bImportCounts;
import com.yuanyuan.web.admin.b2b.B2bImportDtos.B2bImportImage;
import com.yuanyuan.web.admin.b2b.B2bImportDtos.B2bImportTodo;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 规格表导入的请求与响应（变更 b2b-#44）。展示内容沿用编辑接口的字段与上限；底价等内部字段只进 b2b_product_trade。
 * 这里只设防滥用上限，业务判定在导入器（进待补清单）。金额以字符串收发（API 规范 §2）。
 */
final class B2bSpecSheetDtos {

    private B2bSpecSheetDtos() {}

    private static <T> List<T> list(List<T> in) {
        return in == null ? List.of() : in;
    }

    record B2bSpecSheetRequest(
            @NotNull @Valid B2bSheetCategory category,
            @NotNull @Size(max = 200) List<@Valid @NotNull B2bSheetListing> listings) {

        SpecSheetRequest toApi() {
            return new SpecSheetRequest(
                    category.toApi(),
                    list(listings).stream().map(B2bSheetListing::toApi).toList());
        }
    }

    record B2bSheetCategory(
            @Size(max = 64) String slug,
            int sort,
            @Valid B2bBilingual name,
            @Valid B2bBilingual intro,
            @Valid B2bImportImage cover,
            @Valid B2bBilingual coverAlt,
            @Size(max = 255) String backendCategoryName) {

        SheetCategory toApi() {
            return new SheetCategory(
                    slug,
                    sort,
                    name == null ? null : name.toApi(),
                    intro == null ? null : intro.toApi(),
                    cover == null ? null : cover.toApi(),
                    coverAlt == null ? null : coverAlt.toApi(),
                    backendCategoryName);
        }
    }

    record B2bSheetListing(
            @Size(max = 32) String refNo,
            @Size(max = 80) String slug,
            int sort,
            @Size(max = 255) String familyNameEn,
            @NotNull @Valid B2bListingContent content,
            @Size(max = 8) List<@Valid @NotNull B2bImportImage> media,
            @Size(max = 20) List<@Valid @NotNull B2bImportImage> detailImages,
            @Size(max = 30) List<@Valid @NotNull B2bSheetProduct> products) {

        SheetListing toApi() {
            return new SheetListing(
                    refNo,
                    slug,
                    sort,
                    familyNameEn,
                    content.toApi(),
                    list(media).stream().map(B2bImportImage::toApi).toList(),
                    list(detailImages).stream().map(B2bImportImage::toApi).toList(),
                    list(products).stream().map(B2bSheetProduct::toApi).toList());
        }
    }

    /** 一行规格表：key 有条码用条码，没有用 表名-行号；trade 是内部贸易信息。 */
    record B2bSheetProduct(
            @Size(max = 40) String key,
            @Size(max = 255) String titleEn,
            @Size(max = 14) String gtin,
            @Valid B2bBilingual variantName,
            BigDecimal weightLb,
            BigDecimal netValue,
            @Size(max = 8) String netUnit,
            @Valid B2bImportImage image,
            @NotNull @Valid B2bSheetTrade trade) {

        SheetProduct toApi() {
            return new SheetProduct(
                    key,
                    titleEn,
                    gtin,
                    variantName == null ? null : variantName.toApi(),
                    weightLb,
                    netValue,
                    netUnit,
                    image == null ? null : image.toApi(),
                    trade.toApi(key));
        }
    }

    record B2bSheetTrade(
            BigDecimal floorPrice,
            @Size(max = 3) String currency,
            @Size(max = 8) String incoterm,
            Integer moqQty,
            @Size(max = 255) String sourceRef,
            @Size(max = 80) Map<@Size(max = 80) String, @Size(max = 1000) String> raw) {

        ImportedTrade toApi(String key) {
            return new ImportedTrade(key, floorPrice, currency, incoterm, moqQty, sourceRef, raw);
        }
    }

    /** 系列 created / updated / unchanged；productsCreated 新建的变体产品；trades 内部贸易信息；category 展示类目。 */
    record B2bSpecSheetReport(
            B2bImportCounts listings,
            int productsCreated,
            B2bImportCounts trades,
            B2bImportCounts category,
            List<B2bImportTodo> todos) {

        static B2bSpecSheetReport of(SpecSheetReport r, B2bAdminSupport support) {
            return new B2bSpecSheetReport(
                    B2bImportCounts.of(r.listings()),
                    r.productsCreated(),
                    B2bImportCounts.of(r.trades()),
                    B2bImportCounts.of(r.category()),
                    r.todos().stream().map(t -> B2bImportTodo.of(t, support)).toList());
        }
    }
}
