package com.yuanyuan.product.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 商品导出导入（中国站 §5.11 第 1 条，B7，C4-1c，变更 cn-#16、#42）：两站商品不共享，运营在一站导出产品为 JSON（{@value #FORMAT}），
 * 在另一站导入。导入不直接建品：按目标站类目把文件转成发品协议文档（listing-md/v1）走站内发品（工作台调用方、seller 1），
 * 生成待审核的新品提交与未上架的草稿 offer；价格、库存、运费模板不带（各站自己定），图片由发品转存到本站存储。
 *
 * <p>类目、品牌两站各自建，没有跨站稳定编码：导出带类目名称路径，导入由运营选目标类目（可按叶子类目名称推荐）；属性按属性编码对应，
 * 目标类目没有的属性丢掉。包装尺寸不在产品上（发品时只用于校验），导入时由运营填写。
 */
public interface ProductTransferApi {

    String FORMAT = "product-transfer/v1";

    /** 导出产品（只支持实物）：不存在 PRODUCT_NOT_FOUND，非实物 PRODUCT_TRANSFER_UNSUPPORTED。 */
    TransferDocument export(long productId);

    /** 按导出文件里的叶子类目名称推荐目标站类目（最多 5 个）。 */
    List<ListingProtocolApi.CategoryHit> suggestCategories(TransferDocument document);

    /**
     * 导入为待审核草稿：转成发品协议文档后提交（externalRef = XFER-来源站-来源产品号，同一来源重复导入按修订号递增）。
     * 文件格式不对 PRODUCT_TRANSFER_INVALID；目标类目不存在等由发品校验给出问题清单（提交状态 VALIDATION_FAILED，不建任何数据）。
     */
    ImportResult importAsDraft(ImportCommand command);

    /**
     * 导出文件。金额、库存一律不带。
     *
     * @param sourceSite 来源站点身份（如 vsmall.2c）
     * @param categoryPath 来源类目名称路径（根 → 叶）
     * @param attributes 非变体属性：属性编码 → 值（枚举取值文本，数值为数字字符串）
     * @param variantAttrs 变体属性：属性编码 → 值
     * @param weightLb 包装重量（磅，库里保持英制）
     * @param packageDimsIn 包装尺寸（英寸，长宽高）；来源站没有时为空，导入时填
     */
    record TransferDocument(
            String format,
            String sourceSite,
            long sourceProductId,
            Instant exportedAt,
            List<String> categoryPath,
            String brand,
            String modelNumber,
            String gtin,
            String title,
            List<String> keyFeatures,
            String description,
            List<String> inTheBox,
            Map<String, List<String>> attributes,
            Map<String, String> variantAttrs,
            BigDecimal weightLb,
            List<BigDecimal> packageDimsIn,
            List<TransferImage> images) {}

    /** @param role MAIN / GALLERY */
    record TransferImage(String url, String role, String altText) {}

    /**
     * @param categoryId 目标站叶子类目
     * @param packageDimsIn 包装尺寸（英寸），为空时用文件里的
     */
    record ImportCommand(TransferDocument document, long categoryId, List<BigDecimal> packageDimsIn, long operatorId) {}

    /**
     * @param markdown 实际提交的发品文档（校验不过时运营可在发品工作台改了再提交）
     * @param droppedAttributes 目标类目没有、未带过去的属性编码
     */
    record ImportResult(
            String externalRef,
            int revision,
            String markdown,
            List<String> droppedAttributes,
            ListingProtocolApi.SubmissionView submission) {}
}
