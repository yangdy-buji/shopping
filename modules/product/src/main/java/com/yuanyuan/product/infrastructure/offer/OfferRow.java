package com.yuanyuan.product.infrastructure.offer;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.LocalDateTime;

/** 表 offer（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("offer")
public class OfferRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public Long shopId;
    public Long productId;
    public Long familyId;
    public String sellerSku;
    public String itemCondition;
    public String saleMode;
    public String pricingUnitMode;
    public String measureUnit;
    public FulfillmentType fulfillmentType;
    public String fulfillmentConfig;
    public String deliveryModes;
    public Long freightTemplateId;
    public Integer handlingDays;
    public Long warrantyTermsId;
    public String returnPolicy;
    public Boolean giftOnly;
    public String titleSuffix;
    public String status;
    public String banReason;
    /** 系统下架原因码（S10：SUPPLIER_DELISTED / SUPPLIER_COST_PAUSED），上架时清空。 */
    public String offShelfReason;

    public Long submissionId;
    public Boolean publishIntent;
    public String contentReviewStatus;
    public String contentReviewNote;
    public Long capFlags;
    public String tags;
    public String extAttrs;
    public String createdVia;
    public LocalDateTime onShelfAt;
    public LocalDateTime firstOnShelfAt;
    /** 逻辑删除：0 未删除，删除后等于 id（变更 iteration-5 #1054）；新建时不写，库里缺省 0。 */
    public Long deletedId;

    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;

    public boolean deleted() {
        return deletedId != null && deletedId != 0;
    }
}
