package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** delivery_delay_notice 行（public 字段，列名下划线自动映射）。 */
@TableName("delivery_delay_notice")
public class DelayNoticeRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String deliveryNo;
    public String orderNo;
    public Long buyerId;
    public Integer seq;
    public LocalDateTime originalShipBy;
    public LocalDate newShipBy;
    public Boolean consentRequired;
    public LocalDateTime consentDeadlineAt;
    public LocalDateTime sentAt;
    public String channel;
    public String response;
    public LocalDateTime respondedAt;
    public String responseSource;
}
