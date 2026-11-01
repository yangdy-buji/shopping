package com.yuanyuan.user.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.Map;

/** 敏感操作审计（operation_log，只追加）。与业务在同一本地事务内调用，失败随业务回滚。 */
public interface AuditApi {

    void record(AuditRecordCommand cmd);

    PageResult<AuditView> query(AuditQuery query, PageQuery page);

    /**
     * @param requestId 幂等键；为空时自动生成
     * @param detail 变更前后的关键字段，不放明文个人信息
     */
    record AuditRecordCommand(
            String requestId,
            String accountType,
            long accountId,
            Long sellerId,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail,
            String reason,
            String ip) {}

    record AuditQuery(
            String accountType,
            Long accountId,
            String action,
            String targetType,
            String targetId,
            Instant from,
            Instant to) {}

    record AuditView(
            long id,
            String accountType,
            long accountId,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail,
            String reason,
            String ip,
            Instant createdAt) {}
}
