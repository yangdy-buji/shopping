package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("merchant_feed_item")
public class MerchantFeedItemRow {
    @TableId(type = IdType.INPUT)
    public Long offerId;

    public Long productId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    public String availability;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    public String excludedReason;

    public String contentHash;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    public LocalDateTime unavailableSince;

    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
