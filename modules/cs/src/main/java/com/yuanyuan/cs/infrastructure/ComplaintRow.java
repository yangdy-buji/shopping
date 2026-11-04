package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** complaint 行（JSON 列以文本存取）。 */
@TableName("complaint")
public class ComplaintRow {
    @TableId(type = IdType.INPUT)
    public String caseNo;

    public String targetType;
    public String reasonCode;
    public String description;
    /** JSON 数组：文件键 */
    public String evidence;

    public LocalDateTime sellerReplyDueAt;
    public String sellerReply;
    public LocalDateTime sellerRepliedAt;
    public String ruling;
    public String rulingReason;
    /** JSON 数组：{type, refNo} */
    public String dispositions;

    public String rulingRequestId;
    public Long ruledBy;
    public LocalDateTime ruledAt;
    public String appealStatus;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
