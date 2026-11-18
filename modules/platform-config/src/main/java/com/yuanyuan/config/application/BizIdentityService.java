package com.yuanyuan.config.application;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.ShipNodeType;
import com.yuanyuan.config.domain.BizIdentityRules;
import com.yuanyuan.config.infrastructure.BizIdentityMapper;
import com.yuanyuan.config.infrastructure.BizIdentityRow;
import com.yuanyuan.spi.BizIdentity;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 业务身份注册表与解析器（平台 SPI 计划 A2，变更 platform-spi #4–#8）：30 秒快照，规则在 {@link BizIdentityRules}。新增与启停（R6，
 * 变更 platform-spi #276）按表里的当前状态校验，提交后清空本实例快照。
 */
@Service
class BizIdentityService implements BizIdentityApi {

    /** 根在前（段数少的在前），同层按编码。 */
    static final Comparator<BizIdentityView> TREE_ORDER = Comparator.comparingInt(
                    (BizIdentityView v) -> v.code().split("\\.").length)
            .thenComparing(BizIdentityView::code);

    private static final Logger log = LoggerFactory.getLogger(BizIdentityService.class);

    private final BizIdentityMapper rows;
    private final Clock clock;
    private final RefreshingSnapshot<List<BizIdentityView>> snapshot;

    BizIdentityService(BizIdentityMapper rows, Clock clock) {
        this.rows = rows;
        this.clock = clock;
        this.snapshot = new RefreshingSnapshot<>(this::load, Duration.ofSeconds(30), clock, List.of());
    }

    private List<BizIdentityView> load() {
        return rows.selectList(null).stream()
                .map(BizIdentityService::view)
                .sorted(TREE_ORDER)
                .toList();
    }

    @Override
    public BizIdentity resolve(long sellerId, FulfillmentType fulfillmentType, ShipNodeType shipNodeType) {
        Map<String, Boolean> active = snapshot.get().stream()
                .collect(Collectors.toUnmodifiableMap(BizIdentityView::code, BizIdentityView::active));
        return BizIdentityRules.resolve(sellerId, fulfillmentType, shipNodeType, active);
    }

    @Override
    public boolean exists(String code) {
        return snapshot.get().stream().anyMatch(v -> v.code().equals(code));
    }

    @Override
    public List<BizIdentityView> list() {
        return snapshot.get();
    }

    @Override
    @Transactional
    public BizIdentityView create(CreateCommand cmd) {
        Map<String, String> statuses = statusesFromTable();
        BizException violation = BizIdentityRules.createViolation(cmd.code(), cmd.name(), statuses);
        if (violation != null) {
            throw violation;
        }
        BizIdentity identity = BizIdentity.of(cmd.code().strip());
        LocalDateTime now = now();
        BizIdentityRow row = new BizIdentityRow();
        row.code = identity.code();
        row.name = cmd.name().strip();
        row.parentCode = identity.parent().map(BizIdentity::code).orElse(null);
        row.status = BizIdentityView.ACTIVE;
        row.version = 1;
        row.createdBy = cmd.operatorId();
        row.createdAt = now;
        row.updatedBy = cmd.operatorId();
        row.updatedAt = now;
        try {
            rows.insert(row);
        } catch (DuplicateKeyException e) {
            throw new BizException(ConfigError.CONFIG_BIZ_IDENTITY_EXISTS);
        }
        afterCommit(snapshot::invalidate);
        log.info("biz identity {} created by staff {}", row.code, cmd.operatorId());
        return view(row);
    }

    @Override
    @Transactional
    public StatusChange setStatus(SetStatusCommand cmd) {
        BizIdentityRow row = cmd.code() == null ? null : rows.selectById(cmd.code());
        if (row == null) {
            throw new BizException(ConfigError.CONFIG_BIZ_IDENTITY_NOT_FOUND);
        }
        String target = cmd.active() ? BizIdentityView.ACTIVE : BizIdentityView.DISABLED;
        int version = row.version == null ? 1 : row.version;
        if (target.equals(row.status)) {
            return new StatusChange(row.code, row.status, row.status, version);
        }
        BizException violation = BizIdentityRules.statusViolation(row.code, cmd.active(), statusesFromTable());
        if (violation != null) {
            throw violation;
        }
        int n = rows.update(
                null,
                new UpdateWrapper<BizIdentityRow>()
                        .set("status", target)
                        .set("updated_by", cmd.operatorId())
                        .set("updated_at", now())
                        .setSql("version = version + 1")
                        .eq("code", row.code)
                        .eq("version", cmd.expectedVersion()));
        if (n == 0) {
            throw new BizException(ConfigError.CONFIG_VERSION_CONFLICT);
        }
        afterCommit(snapshot::invalidate);
        log.info("biz identity {} set {} by staff {}", row.code, target, cmd.operatorId());
        return new StatusChange(row.code, row.status, target, cmd.expectedVersion() + 1);
    }

    /** 写操作按表里的当前状态校验（不用 30 秒快照）。 */
    private Map<String, String> statusesFromTable() {
        Map<String, String> out = new LinkedHashMap<>();
        rows.selectList(null).forEach(r -> out.put(r.code, r.status));
        return out;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }

    private static BizIdentityView view(BizIdentityRow r) {
        return new BizIdentityView(
                r.code,
                r.name,
                r.parentCode,
                r.status,
                r.version == null ? 1 : r.version,
                r.updatedAt == null ? null : r.updatedAt.toInstant(ZoneOffset.UTC));
    }
}
