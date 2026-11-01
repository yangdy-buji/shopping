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
        r.requestId = cmd.requestId() == null ? Hashes.randomToken(16) : cmd.requestId();
        r.accountType = cmd.accountType();
        r.accountId = cmd.accountId();
        r.sellerId = cmd.sellerId();
        r.action = cmd.action();
        r.targetType = cmd.targetType();
        r.targetId = cmd.targetId();
        r.detail = cmd.detail() == null ? null : json.writeValueAsString(cmd.detail());
        r.reason = cmd.reason();
        r.ip = cmd.ip();
        r.createdAt = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        try {
            logs.insert(r);
        } catch (DuplicateKeyException e) {
            // 幂等：同一请求号只记一次
        }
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
