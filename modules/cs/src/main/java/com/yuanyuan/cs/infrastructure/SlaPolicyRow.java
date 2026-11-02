package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** sla_policy 行。 */
@TableName("sla_policy")
public class SlaPolicyRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String queueCode;
    public String priority;
    public String channel;
    public Integer firstResponseMinutes;
    public Integer resolveMinutes;
    public Integer businessHoursOnly;
    public String escalation;
    public String status;
    public LocalDateTime updatedAt;
}
