package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("risk_config")
public class RiskConfigRow {
    @TableId(type = IdType.INPUT)
    public String configKey;

    /** JSON。 */
    public String configValue;

    public Long updatedBy;
    public LocalDateTime updatedAt;
}
