package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("otp_challenge")
public class OtpChallengeRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String channel;
    public String targetHash;
    public String codeHash;
    public String purpose;
    public Integer attempts;
    public Integer maxAttempts;
    public LocalDateTime expiresAt;
    public LocalDateTime consumedAt;
    public String ip;
    public String deviceId;
    public LocalDateTime createdAt;
}
