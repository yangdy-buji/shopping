package com.yuanyuan.config.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("job_run")
public class JobRunRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String job;
    public String triggerType;
    public String status;
    public Long requestedBy;
    public String reason;
    public LocalDateTime requestedAt;
    public LocalDateTime startedAt;
    public LocalDateTime finishedAt;
    public Long durationMs;
    public String error;
}
