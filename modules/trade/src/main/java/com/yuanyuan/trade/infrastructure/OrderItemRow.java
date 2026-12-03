package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("order_item")
public class OrderItemRow {
    @TableId(type = IdType.INPUT)
    public Long itemId;

    public String orderNo;
    public Long sellerId;
    public Long productId;
    public Long offerId;
    public String itemType;
    public Long parentItemId;
    public String serviceMode;
    /** 仅送装一体：下单时占用的时段 JSON（order_item.service_appointment）。 */
    public String serviceAppointment;

    public Long giftPromotionId;
    public String giftLineKey;
    public Long planId;
    public String lineKey;
    public Long cartItemId;
    public String title;
    public String image;
    public String saleAttrs;
    public String productSnapshot;
    public String offerSnapshot;
    public String taxCode;
    public LocalDateTime signedAt;
    public BigDecimal unitPrice;
    public BigDecimal regularPrice;
    public String priceSource;
    public Long priceVersion;
    public BigDecimal quantity;
    public BigDecimal itemAmount;
    public BigDecimal discountAmount;
    public BigDecimal taxAmount;
    /** 价内税额（中国站价内含税 cn-#37，含在 pay_amount 里，不另收）；价外税站点为空。 */
    public BigDecimal includedTaxAmount;
    /** 价内含税的税率（小数，如 0.1300）；价外税站点为空。 */
    public BigDecimal taxRate;

    public BigDecimal payAmount;
    public BigDecimal refundedAmount;
    public BigDecimal refundedQuantity;
    public String currency;
    public String afterSalePolicy;
    public String aftersaleStatus;
    public String tags;
    public String extAttrs;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;
}
