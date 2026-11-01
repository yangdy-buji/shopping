package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PriceDailyMapper extends BaseMapper<PriceDailyRow> {

    /** 同一业务日重跑覆盖（任务可重入）。 */
    @Insert("INSERT INTO price_daily (offer_id, biz_date, product_id, effective_price, regular_price, currency,"
            + " on_sale, on_shelf, units_sold, created_at) VALUES (#{offerId}, #{bizDate}, #{productId},"
            + " #{effectivePrice}, #{regularPrice}, #{currency}, #{onSale}, #{onShelf}, #{unitsSold}, #{createdAt})"
            + " ON DUPLICATE KEY UPDATE product_id = VALUES(product_id), effective_price = VALUES(effective_price),"
            + " regular_price = VALUES(regular_price), currency = VALUES(currency), on_sale = VALUES(on_sale),"
            + " on_shelf = VALUES(on_shelf), units_sold = VALUES(units_sold)")
    int upsert(PriceDailyRow row);
}
