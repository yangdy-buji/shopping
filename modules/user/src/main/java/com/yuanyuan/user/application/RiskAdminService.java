package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.RiskAdminApi;
import com.yuanyuan.user.api.RiskApi.BlockType;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.RiskApi.RiskVerdict;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.RiskValues;
import com.yuanyuan.user.infrastructure.RiskBlocklistMapper;
import com.yuanyuan.user.infrastructure.RiskBlocklistRow;
import com.yuanyuan.user.infrastructure.RiskConfigRow;
import com.yuanyuan.user.infrastructure.RiskDecisionMapper;
import com.yuanyuan.user.infrastructure.RiskDecisionRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 风控管理：黑名单增删查、阈值、判定记录。写操作与审计同一事务（审计 detail 只放脱敏展示值）。 */
@Service
class RiskAdminService implements RiskAdminApi {

    private static final TypeReference<List<String>> LIST = new TypeReference<>() {};

    private final RiskBlocklistMapper blocks;
    private final RefundRiskService refundRisks;
    private final RiskDecisionMapper decisions;
    private final RiskConfigStore config;
    private final AuditApi audit;
    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final SecurityKeys keys;
    private final JsonMapper json;
    private final Clock clock;

    RiskAdminService(
            RiskBlocklistMapper blocks,
            RiskDecisionMapper decisions,
            RiskConfigStore config,
            AuditApi audit,
            JdbcClient jdbc,
            IdGenerator ids,
            SecurityKeys keys,
            JsonMapper json,
            Clock clock,
            RefundRiskService refundRisks) {
        this.refundRisks = refundRisks;
        this.blocks = blocks;
        this.decisions = decisions;
        this.config = config;
        this.audit = audit;
        this.jdbc = jdbc;
        this.ids = ids;
        this.keys = keys;
        this.json = json;
        this.clock = clock;
    }

    // ---------- 黑名单 ----------

    /**
     * 加入风控黑名单（手工）：值按类型规范化后以 HMAC 哈希存储，只留打码的展示值；理由必填（≤255），到期时间须在未来。先 INSERT IGNORE 建行
     * （避免对不存在的行加间隙锁）；已在名单且仍有效的直接返回（幂等），已移除或已过期的按 version 条件重新启用。记审计并返回名单行 id。
     */
    @Override
    @Transactional
    public Long addBlock(AddBlockCommand cmd) {
        if (cmd == null || cmd.type() == null || cmd.operatorId() == null) {
            throw new BizException(UserError.RISK_BLOCK_INVALID);
        }
        String normalized = RiskValues.normalize(cmd.type(), cmd.rawValue());
        String reason = cmd.reason() == null ? "" : cmd.reason().trim();
        if (normalized == null
                || reason.isEmpty()
                || reason.length() > 255
                || (cmd.expiresAt() != null && !cmd.expiresAt().isAfter(clock.instant()))) {
            throw new BizException(UserError.RISK_BLOCK_INVALID);
        }
        String hash = RiskValues.hash(keys.hmacKey(), cmd.type(), normalized);
        String display = RiskValues.display(cmd.type(), cmd.rawValue(), normalized);
        LocalDateTime now = now();
        LocalDateTime expiresAt =
                cmd.expiresAt() == null ? null : LocalDateTime.ofInstant(cmd.expiresAt(), ZoneOffset.UTC);
        // 先 INSERT IGNORE 建行（不对不存在的行加锁，避免间隙锁死锁），已存在再按状态处理
        long newId = ids.nextId();
        int inserted = jdbc.sql("""
                        INSERT IGNORE INTO risk_blocklist
                          (id, `type`, value_hash, value_display, reason, source, expires_at, status, created_by,
                           version, created_at, updated_at)
                        VALUES (:id, :type, :hash, :display, :reason, 'MANUAL', :expiresAt, 'ACTIVE', :by, 0, :now, :now)""")
                .param("id", newId)
                .param("type", cmd.type().name())
                .param("hash", hash)
                .param("display", display)
                .param("reason", reason)
                .param("expiresAt", expiresAt)
                .param("by", cmd.operatorId())
                .param("now", now)
                .update();
        long id = newId;
        if (inserted == 0) {
            RiskBlocklistRow existing = blocks.selectOne(new QueryWrapper<RiskBlocklistRow>()
                    .eq("`type`", cmd.type().name())
                    .eq("value_hash", hash));
            id = existing.id;
            boolean live =
                    "ACTIVE".equals(existing.status) && (existing.expiresAt == null || existing.expiresAt.isAfter(now));
            if (live) {
                return id; // 幂等：已在名单中
            }
            int n = blocks.update(
                    null,
                    new UpdateWrapper<RiskBlocklistRow>()
                            .set("status", "ACTIVE")
                            .set("value_display", display)
                            .set("reason", reason)
                            .set("source", "MANUAL")
                            .set("expires_at", expiresAt)
                            .set("created_by", cmd.operatorId())
                            .set("removed_by", null)
                            .set("version", existing.version + 1)
                            .set("updated_at", now)
                            .eq("id", existing.id)
                            .eq("version", existing.version));
            if (n == 0) {
                throw new BizException(CommonError.COMMON_CONFLICT);
            }
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", cmd.type().name());
        detail.put("value", display);
        detail.put("expiresAt", cmd.expiresAt() == null ? null : cmd.expiresAt().toString());
        audit(cmd.requestId(), cmd.operatorId(), "risk:block:add", "RISK_BLOCK", String.valueOf(id), detail, reason);
        return id;
    }

    @Override
    @Transactional
    public void removeBlock(Long blockId, Long operatorId, String reason) {
        RiskBlocklistRow r = blockId == null ? null : blocks.selectById(blockId);
        if (r == null) {
            throw new BizException(UserError.RISK_BLOCK_NOT_FOUND);
        }
        if ("REMOVED".equals(r.status)) {
            return;
        }
        int n = blocks.update(
                null,
                new UpdateWrapper<RiskBlocklistRow>()
                        .set("status", "REMOVED")
                        .set("removed_by", operatorId)
                        .set("version", r.version + 1)
                        .set("updated_at", now())
                        .eq("id", r.id)
                        .eq("version", r.version));
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        audit(
                null,
                operatorId,
                "risk:block:remove",
                "RISK_BLOCK",
                String.valueOf(r.id),
                Map.of("type", r.type, "value", r.valueDisplay),
                reason == null || reason.isBlank() ? null : reason.trim());
    }

    @Override
    public PageResult<BlockView> listBlocks(BlockType type, PageQuery page) {
        QueryWrapper<RiskBlocklistRow> w = new QueryWrapper<RiskBlocklistRow>()
                .eq("status", "ACTIVE")
                .eq(type != null, "`type`", type == null ? null : type.name());
        long total = blocks.selectCount(w);
        LocalDateTime now = now();
        List<BlockView> items =
                blocks
                        .selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset()))
                        .stream()
                        .map(r -> new BlockView(
                                r.id,
                                BlockType.valueOf(r.type),
                                r.valueDisplay,
                                r.reason,
                                r.source,
                                instant(r.expiresAt),
                                r.expiresAt != null && !r.expiresAt.isAfter(now),
                                r.createdBy,
                                instant(r.createdAt)))
                        .toList();
        return PageResult.of(items, total, page);
    }

    // ---------- 阈值 ----------

    @Override
    @Transactional
    public void updateConfig(String key, Map<String, Object> value, Long operatorId) {
        Map<String, Object> normalized = RiskConfigStore.validate(key, value);
        if (operatorId == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        RiskConfigRow before = config.rows().get(key);
        Map<String, Object> beforeValue = config.value(key, before);
        jdbc.sql("""
                        INSERT INTO risk_config (config_key, config_value, updated_by, updated_at)
                        VALUES (:key, :value, :by, :now)
                        ON DUPLICATE KEY UPDATE config_value = VALUES(config_value), updated_by = VALUES(updated_by),
                          updated_at = VALUES(updated_at)""")
                .param("key", key)
                .param("value", json.writeValueAsString(normalized))
                .param("by", operatorId)
                .param("now", now())
                .update();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("before", beforeValue);
        detail.put("after", normalized);
        audit(null, operatorId, "risk:config:update", "RISK_CONFIG", key, detail, null);
        config.invalidate();
    }

    @Override
    public List<RiskConfigView> listConfigs() {
        Map<String, RiskConfigRow> rows = config.rows();
        List<RiskConfigView> out = new ArrayList<>();
        for (String key : RiskConfigStore.keys()) {
            RiskConfigRow r = rows.get(key);
            out.add(new RiskConfigView(
                    key,
                    config.value(key, r),
                    r == null,
                    r == null ? null : r.updatedBy,
                    r == null ? null : instant(r.updatedAt)));
        }
        return out;
    }

    // ---------- 判定记录 ----------

    @Override
    public PageResult<RiskDecisionView> listDecisions(RiskDecisionQuery q, PageQuery page) {
        RiskDecisionQuery query = q == null ? new RiskDecisionQuery(null, null, null, null, null) : q;
        QueryWrapper<RiskDecisionRow> w = new QueryWrapper<RiskDecisionRow>()
                .eq(
                        query.scene() != null,
                        "scene",
                        query.scene() == null ? null : query.scene().name())
                .eq(
                        query.verdict() != null,
                        "decision",
                        query.verdict() == null ? null : query.verdict().name())
                .eq(query.actorId() != null && !query.actorId().isBlank(), "actor_id", query.actorId())
                .ge(query.from() != null, "created_at", time(query.from()))
                .lt(query.to() != null, "created_at", time(query.to()));
        long total = decisions.selectCount(w);
        List<RiskDecisionView> items =
                decisions
                        .selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset()))
                        .stream()
                        .map(r -> new RiskDecisionView(
                                r.id,
                                RiskScene.valueOf(r.scene),
                                r.actorType,
                                r.actorId,
                                RiskVerdict.valueOf(r.decision),
                                json.readValue(r.reasons, LIST),
                                r.score == null ? 0 : r.score,
                                r.ip == null ? null : PiiMasker.maskIp(r.ip),
                                r.bizNo,
                                r.challengePassed == null ? null : r.challengePassed == 1,
                                instant(r.createdAt)))
                        .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    @Transactional(readOnly = true)
    public com.yuanyuan.user.api.RiskApi.RefundRiskView refundRisk(long buyerId) {
        return refundRisks.view(buyerId);
    }

    @Override
    @Transactional
    public com.yuanyuan.user.api.RiskApi.RefundRiskView setRefundAbuse(SetRefundAbuseCommand cmd) {
        if (cmd == null
                || cmd.operatorId() == null
                || cmd.status() == null
                || !java.util.Set.of("NONE", "CLEARED", "LISTED").contains(cmd.status())
                || cmd.reason() == null
                || cmd.reason().isBlank()) {
            throw new com.yuanyuan.common.BizException(com.yuanyuan.common.CommonError.COMMON_INVALID_ARGUMENT);
        }
        refundRisks.setManual(cmd.buyerId(), cmd.status(), cmd.operatorId(), cmd.reason());
        audit(
                cmd.requestId(),
                cmd.operatorId(),
                "risk:refund-abuse:update",
                "USER",
                String.valueOf(cmd.buyerId()),
                Map.of("status", cmd.status()),
                cmd.reason());
        return refundRisks.view(cmd.buyerId());
    }

    private void audit(
            String requestId,
            Long operatorId,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail,
            String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                requestId, "ADMIN", operatorId, null, action, targetType, targetId, detail, reason, null));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static LocalDateTime time(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
