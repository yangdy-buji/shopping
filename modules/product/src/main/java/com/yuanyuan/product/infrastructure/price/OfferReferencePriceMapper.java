package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface OfferReferencePriceMapper extends BaseMapper<OfferReferencePriceRow> {

    /** 每晚重算覆盖（任务可重入）。 */
    @Insert("INSERT INTO offer_reference_price (offer_id, product_id, was_price, was_days, sale_days_90, was_eligible,"
            + " msrp, currency, computed_at) VALUES (#{offerId}, #{productId}, #{wasPrice}, #{wasDays}, #{saleDays90},"
            + " #{wasEligible}, #{msrp}, #{currency}, #{computedAt}) ON DUPLICATE KEY UPDATE"
            + " product_id = VALUES(product_id), was_price = VALUES(was_price), was_days = VALUES(was_days),"
            + " sale_days_90 = VALUES(sale_days_90), was_eligible = VALUES(was_eligible), msrp = VALUES(msrp),"
            + " currency = VALUES(currency), computed_at = VALUES(computed_at)")
    int upsert(OfferReferencePriceRow row);
}
