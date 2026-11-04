package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 recall_case（变更 iteration-5 #64、#65）。product_ids / offer_ids 为 JSON 数组文本。 */
@TableName("recall_case")
public class RecallCaseRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String recallNo;
    public String title;
    public String productIds;
    public String offerIds;
    public String cpscRef;
    public String hazard;
    public String remedy;
    public String noticeUrl;
    public String noticeText;
    public String status;
    public Long createdBy;
    public Long closedBy;
    public LocalDateTime closedAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
