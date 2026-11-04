package com.yuanyuan.product.infrastructure.offer;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** offer_service 行（主商品 offer 与服务 offer 的绑定，迭代 6 切片 6A）。 */
@TableName("offer_service")
public class OfferServiceRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long offerId;
    public Long serviceOfferId;
    public String binding;
    public String exclusiveGroup;
    public Boolean requiresOnSite;
    public Integer sortOrder;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
