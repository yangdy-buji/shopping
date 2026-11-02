package com.yuanyuan.user.infrastructure;

import java.time.LocalDateTime;

/** consent_state 读取行（主键为 subject_type + subject_id + purpose，只经 ConsentStateMapper 的注解 SQL 读写）。 */
public class ConsentStateRow {
    public String subjectType;
    public String subjectId;
    public String purpose;
    public String status;
    public String textVersion;
    public LocalDateTime updatedAt;
}
