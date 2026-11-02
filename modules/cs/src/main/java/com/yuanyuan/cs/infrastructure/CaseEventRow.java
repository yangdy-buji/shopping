package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** cs_case_event 行（工单时间线）。 */
@TableName("cs_case_event")
public class CaseEventRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String caseNo;
    public String requestId;
    public String eventType;
    public String fromStatus;
    public String toStatus;
    public String actorType;
    public Long actorId;
    public String content;
    public String conversationRef;
    public String visibleTo;
    public LocalDateTime createdAt;
}
