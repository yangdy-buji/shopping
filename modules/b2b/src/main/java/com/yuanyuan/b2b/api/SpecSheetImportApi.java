package com.yuanyuan.b2b.api;

import com.yuanyuan.b2b.api.ListingImportApi.ImportCounts;
import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.api.ListingImportApi.ImportOptions;
import com.yuanyuan.b2b.api.ListingImportApi.ImportTodo;
import com.yuanyuan.b2b.api.ProductTradeAdminApi.ImportedTrade;
import java.math.BigDecimal;
import java.util.List;

/**
 * 供货商规格表（Excel）导入（设计 22-B2B 贸易站 §4.4，变更 b2b-#44）：一个系列一个展示商品，系列下每个颜色 / 香型 / 规格一个变体产品（产品库同一个款，
 * 变体维度「款式」），可选款式、成分表、详情长图进展示内容；EXW 底价、起订量、装箱原始数据进内部的 b2b_product_trade，不进展示内容与快照。
 *
 * <p>解析 Excel、抽图、上传、译文由脚本（scripts/b2b/import_spec_sheet.py）完成，这里只收结构化结果。幂等与人工改动规则同站点导入：
 * 展示商品按参考编号，变体产品按 {@link SheetProduct#key()}（存在 b2b_product_trade.source_key），底价按同一个 key 记哈希；
 * 与上次导入写入的不同（后台改过）默认不覆盖、进待补清单。重跑会给已有系列补建新增的变体产品；已建的产品库产品不改。
 */
public interface SpecSheetImportApi {

    SpecSheetReport importSheet(SpecSheetRequest request, ImportOptions options, long operatorId);

    /** @param category 全部系列所在的展示类目（没有就建，并在「B2B 贸易」下建同名后台叶子类目） */
    record SpecSheetRequest(SheetCategory category, List<SheetListing> listings) {}

    record SheetCategory(
            String slug,
            int sort,
            Bilingual name,
            Bilingual intro,
            ImportImage cover,
            Bilingual coverAlt,
            String backendCategoryName) {}

    /**
     * 一个系列。{@code content} 的可选款式由导入器按 {@code products} 生成（传入的忽略）；{@code media} 是首图与图集（1–8 张），
     * 详情长图在 {@code content.detailImages()}。
     */
    record SheetListing(
            String refNo,
            String slug,
            int sort,
            String familyNameEn,
            ListingContent content,
            List<ImportImage> media,
            List<ImportImage> detailImages,
            List<SheetProduct> products) {}

    /**
     * 一个变体（规格表一行）。{@code key}：有条码用条码，没有用 表名-行号；{@code variantName} 的英文同时是产品库「款式」取值（同一系列内不能重复）。
     */
    record SheetProduct(
            String key,
            String titleEn,
            String gtin,
            Bilingual variantName,
            BigDecimal weightLb,
            BigDecimal netValue,
            String netUnit,
            ImportImage image,
            ImportedTrade trade) {}

    /**
     * @param listings 系列的新建 / 更新 / 没变
     * @param productsCreated 新建的变体产品（含给已有系列补建的）
     * @param trades 内部贸易信息（底价等）的新建 / 更新 / 没变
     */
    record SpecSheetReport(
            ImportCounts listings,
            int productsCreated,
            ImportCounts trades,
            ImportCounts category,
            List<ImportTodo> todos) {}
}
