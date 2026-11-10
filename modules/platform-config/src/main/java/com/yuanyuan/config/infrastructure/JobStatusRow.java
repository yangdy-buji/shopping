package com.yuanyuan.config.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;

@TableName("job_status")
public class JobStatusRow {
    @TableId(type = IdType.INPUT)
    public String job;

    public String schedule;
    public Long periodSeconds;
    public Boolean manualAllowed;
    public Boolean active;
    public LocalDateTime lastStartedAt;
    public LocalDateTime lastFinishedAt;
    public Long lastDurationMs;
    public String lastResult;
    public String lastError;
    public LocalDateTime lastSuccessAt;
    public Integer consecutiveFailures;
    public LocalDate statDay;
    public Integer successToday;
    public Integer failureToday;
    public Long maxDurationTodayMs;
    public Long processedToday;
    public Long lastProcessed;
    public Long itemsFailedToday;
    public LocalDateTime registeredAt;
    public LocalDateTime updatedAt;
}
