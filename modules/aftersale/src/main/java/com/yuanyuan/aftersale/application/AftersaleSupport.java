package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 售后模块内部的公共工具：发号、时钟、事务、提交后执行、sys_config 阈值、JSON 与金额换算。 */
@Component
class AftersaleSupport {

    private static final Logger log = LoggerFactory.getLogger(AftersaleSupport.class);

    static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    final IdGenerator ids;
    final Clock clock;
    final ApplicationEventPublisher publisher;
    final SysConfig config;
    private final TransactionTemplate txNew;
    private final TransactionTemplate tx;
    private final TransactionTemplate noTx;
    private final TransactionTemplate nested;

    AftersaleSupport(
            IdGenerator ids,
            Clock clock,
            ApplicationEventPublisher publisher,
            SysConfig config,
            PlatformTransactionManager tm) {
        this.ids = ids;
        this.clock = clock;
        this.publisher = publisher;
        this.config = config;
        this.txNew = new TransactionTemplate(tm);
        this.txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tx = new TransactionTemplate(tm);
        this.noTx = new TransactionTemplate(tm);
        this.noTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        this.nested = new TransactionTemplate(tm);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    /** 独立新事务（提交后回调里只能用新事务）。 */
    <T> T txNew(TransactionCallback<T> action) {
        return txNew.execute(action);
    }

    /**
     * 挂起当前事务（若有）后执行：调其他模块的外部操作前用。afterCommit 回调里线程上仍绑着已提交的旧事务，
     * 被调方 REQUIRED 的写入会加入它（提交与事务事件都不可靠），挂起后被调方自己开新事务（变更 iteration-4 #193）。
     */
    <T> T outsideTx(TransactionCallback<T> action) {
        return noTx.execute(action);
    }

    /**
     * 在当前事务里开保存点执行：action 抛异常时只回滚到保存点（它已写的行撤销、事务的 rollback-only 标记清除），异常照常抛给调用方，
     * 外层事务可以继续提交。用于“主操作必须落库、附带操作失败可以放弃”的场合（首扫即退，变更 iteration-5 #827）。
     * action 里登记的 afterCommit 回调不会随保存点撤销，回调自己要按库里的状态复查。
     */
    void nested(Runnable action) {
        nested.executeWithoutResult(st -> action.run());
    }

    /** 加入当前事务，没有则新建。 */
    <T> T tx(TransactionCallback<T> action) {
        return tx.execute(action);
    }

    long id() {
        return ids.nextId();
    }

    String no(String prefix) {
        return prefix + ids.nextId();
    }

    /** 当前时刻截到毫秒（与 DATETIME(3) 一致）。 */
    Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    LocalDateTime nowUtc() {
        return utc(now());
    }

    static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    static Money money(BigDecimal amount) {
        return amount == null ? null : Money.of(amount, SiteContext.currency());
    }

    static Money moneyOrZero(BigDecimal amount) {
        return amount == null ? Money.zero(SiteContext.currency()) : Money.of(amount, SiteContext.currency());
    }

    static BigDecimal amount(Money m) {
        return m == null ? null : m.amount();
    }

    static Quantity qty(BigDecimal v) {
        return v == null ? Quantity.ZERO : new Quantity(v);
    }

    static String json(Object v) {
        return v == null ? null : JSON.writeValueAsString(v);
    }

    static <T> T readJson(String json, TypeReference<T> type) {
        return json == null || json.isBlank() ? null : JSON.readValue(json, type);
    }

    static List<String> readStrings(String json) {
        List<String> v = readJson(json, new TypeReference<List<String>>() {});
        return v == null ? List.of() : v;
    }

    static Map<String, Object> readMap(String json) {
        Map<String, Object> v = readJson(json, new TypeReference<Map<String, Object>>() {});
        return v == null ? Map.of() : v;
    }

    /** 当前事务提交后执行；没有事务时立即执行。异常只记录，由兜底任务补偿。 */
    void afterCommit(String what, Runnable r) {
        Runnable safe = () -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                log.warn("after-commit task {} failed, left for compensation job: {}", what, e.toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    safe.run();
                }
            });
        } else {
            safe.run();
        }
    }

    /** 政策阈值（sys_config aftersale.*，热调）。 */
    PolicyConfig policy() {
        PolicyConfig d = PolicyConfig.defaults();
        return new PolicyConfig(
                config.getInt("aftersale.return-window-days", d.defaultReturnDays()),
                config.getInt("aftersale.quality-window-days", d.qualityDays()),
                config.getBoolean("aftersale.holiday-extension", d.holidayExtension()),
                configMoney("aftersale.returnless-threshold", d.returnlessThreshold()),
                configMoney("aftersale.fast-refund-max", d.fastRefundMax()),
                config.getDuration("aftersale.inr-wait", d.inrWait()),
                configMoney("aftersale.inr-auto-max", d.inrAutoMax()),
                config.getInt("aftersale.inr-max-count-90d", d.inrMaxCount90d()),
                configMoney("aftersale.return-label-fee-estimate", d.labelFeeEstimate()),
                config.getInt("aftersale.return-window-min-days", d.minReturnDays()));
    }

    Money configMoney(String key, Money def) {
        // 站点币种（cn-#1）：中国站阈值按人民币读，与申请金额同币种比较（C4-1a 发现的 C0 遗留，cn-#40）
        return config.get(key)
                .map(String::trim)
                .map(v -> Money.of(v, SiteContext.currency()))
                .orElse(def);
    }

    Duration configDuration(String key, Duration def) {
        return config.getDuration(key, def);
    }
}
