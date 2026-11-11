package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.infrastructure.OperationLogMapper;
import com.yuanyuan.user.infrastructure.OperationLogRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
class AuditService implements AuditApi {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    /** operation_log.request_id 列宽（VARCHAR(64)）。 */
    static final int REQUEST_ID_MAX = 64;
    /** operation_log.target_id 列宽（VARCHAR(64)）。 */
    static final int TARGET_ID_MAX = 64;

    private final OperationLogMapper logs;
    private final JsonMapper json;
    private final Clock clock;

    AuditService(OperationLogMapper logs, JsonMapper json, Clock clock) {
        this.logs = logs;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public void record(AuditRecordCommand cmd) {
        OperationLogRow r = new OperationLogRow();
        r.requestId = cmd.requestId() == null ? Hashes.randomToken(16) : storedRequestId(cmd.requestId());
        r.accountType = cmd.accountType();
        r.accountId = cmd.accountId();
        r.sellerId = cmd.sellerId();
        r.action = cmd.action();
        r.targetType = cmd.targetType();
        Map<String, Object> detail = cmd.detail();
        r.targetId = cmd.targetId();
        if (r.targetId != null && r.targetId.length() > TARGET_ID_MAX) {
            // 批量操作把多个 id 用逗号拼成目标（如批量上下架），超过列宽曾导致整批回滚、返回 500：
            // 列里存截断形式“前缀…(总数)”，完整列表进 detail.targetIds
            Map<String, Object> d = new java.util.LinkedHashMap<>();
            if (detail != null) {
                d.putAll(detail);
            }
            d.put("targetIds", r.targetId);
            detail = d;
            r.targetId = shortTargetId(r.targetId);
        }
        r.detail = detail == null ? null : json.writeValueAsString(detail);
        r.reason = cmd.reason();
        r.ip = cmd.ip();
        r.createdAt = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        try {
            logs.insert(r);
        } catch (DuplicateKeyException e) {
            // 幂等：同一请求号只记一次
        }
    }

    /**
     * 接口层把幂等键拼成“动作:调用方 requestId”，调用方键较长时会超过列宽（曾导致整个事务回滚、返回 500）。
     * 超长时存 “h:” + SHA-256 十六进制（共 66 位）截到 64 位：同一请求得到同一键，幂等不变；碰撞概率可忽略。
     */
    static String storedRequestId(String requestId) {
        if (requestId.length() <= REQUEST_ID_MAX) {
            return requestId;
        }
        return ("h:" + Hashes.sha256Hex(requestId)).substring(0, REQUEST_ID_MAX);
    }

    /** 超长目标的截断形式：保留开头，末尾标出逗号分隔的总数，如 “2120…,2120…,21…(5)”。 */
    static String shortTargetId(String targetId) {
        String suffix = "…(" + targetId.split(",", -1).length + ")";
        return targetId.substring(0, TARGET_ID_MAX - suffix.length()) + suffix;
    }

    @Override
    public PageResult<AuditView> query(AuditQuery q, PageQuery page) {
        QueryWrapper<OperationLogRow> w = new QueryWrapper<OperationLogRow>()
                .eq(q.accountType() != null, "account_type", q.accountType())
                .eq(q.accountId() != null, "account_id", q.accountId())
                .eq(q.action() != null, "action", q.action())
                .eq(q.targetType() != null, "target_type", q.targetType())
                .eq(q.targetId() != null, "target_id", q.targetId())
                .ge(
                        q.from() != null,
                        "created_at",
                        q.from() == null ? null : LocalDateTime.ofInstant(q.from(), ZoneOffset.UTC))
                .lt(
                        q.to() != null,
                        "created_at",
                        q.to() == null ? null : LocalDateTime.ofInstant(q.to(), ZoneOffset.UTC));
        long total = logs.selectCount(w);
        List<AuditView> items =
                logs.selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset())).stream()
                        .map(r -> new AuditView(
                                r.id,
                                r.accountType,
                                r.accountId,
                                r.action,
                                r.targetType,
                                r.targetId,
                                r.detail == null ? Map.of() : json.readValue(r.detail, MAP),
                                r.reason,
                                r.ip,
                                r.createdAt.toInstant(ZoneOffset.UTC)))
                        .toList();
        return PageResult.of(items, total, page);
    }
}
