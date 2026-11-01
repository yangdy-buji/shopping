package com.yuanyuan.config.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** feature_flag 表行（平台配置模块归属）。 */
@TableName("feature_flag")
public class FeatureFlagRow {
    @TableId(type = IdType.INPUT)
    public String flagKey;

    public Boolean enabled;
    /** 规则 JSON，见 {@link com.yuanyuan.config.domain.FlagRule}；为空表示开启后全量生效。 */
    public String rules;

    public String description;
    public Integer version;
    public Long updatedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
