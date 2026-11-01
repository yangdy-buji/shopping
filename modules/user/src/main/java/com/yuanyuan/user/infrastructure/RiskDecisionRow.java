package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("risk_decision")
public class RiskDecisionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String scene;
    public String actorType;
    public String actorId;
    public String decision;
    /** JSON 数组。 */
    public String reasons;

    public Integer score;
    public String ip;
    public String deviceId;
    public String bizNo;
    public Integer challengePassed;
    public String requestId;
    public LocalDateTime createdAt;
}
