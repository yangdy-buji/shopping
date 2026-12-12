package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("consent_record")
public class ConsentRecordRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String subjectType;
    public String subjectId;
    public String purpose;
    public String status;
    public String source;
    public String textVersion;
    public String ip;
    public String userAgent;
    /** 同意发生的端（web / h5 / miniprogram / app，cn-#63）；旧记录与非注册来源为空。 */
    public String channel;

    public LocalDateTime createdAt;
}
