package com.yuanyuan.b2b.api;

/**
 * 页内“可选款式”的一款（颜色、香型、容量等）：对应本展示商品关联的一个产品。
 *
 * @param productId 产品库产品 id（必须在展示商品关联的产品里，不进快照）
 * @param name 双语款名，发布时须两边都有
 * @param code 条码（EAN-13 / UPC 等 8–14 位数字），没有为空串
 * @param imageKey 该款的图（对象存储 key，同展示图规则），没有为空串
 */
public record VariantItem(Long productId, Bilingual name, String code, String imageKey) {

    public VariantItem {
        name = ListingContent.text(name);
        code = code == null ? "" : code.strip();
        imageKey = imageKey == null ? "" : imageKey.strip();
    }
}
