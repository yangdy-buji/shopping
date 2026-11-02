package com.yuanyuan.user.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.user.domain.ChargebackRiskRules;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 拒付风控打标（系统交互 §5：用户订阅 DisputeOpened / EarlyFraudWarningReceived；变更 iteration-4 #133，原 #51 待确认，用户决定 2026-11-02
 * 按主流做法落地）：按账号记 chargeback_risk_event（事件带付款买家 userId；非买家付款或缺 userId 不记），付款确认（CONFIRM_PAYMENT）判定时
 * 读时计分（{@link ChargebackRiskRules}），参数 sys_config：risk.chargeback.dispute-weight（60）、efw-weight（35）、window-days（365）、
 * challenge-score（65）、block-score（75）。只按账号计，不按卡指纹 / 设备扩散（误伤与测试环境固定指纹）；运营可在黑名单补 CARD / ADDRESS。
 */
@Component
class ChargebackRiskService {

    private static final Logger log = LoggerFactory.getLogger(ChargebackRiskService.class);

    private final JdbcClient jdbc;
    private final ConsumedEventGuard guard;
    private final IdGenerator ids;
    private final SysConfig config;
    private final Clock clock;

    ChargebackRiskService(JdbcClient jdbc, ConsumedEventGuard guard, IdGenerator ids, SysConfig config, Clock clock) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.ids = ids;
        this.config = config;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(DisputeOpened e) {
        if (e.userId() != null && guard.firstTime(e.eventId(), "user.chargebackRisk.dispute")) {
            record(e.userId(), "DISPUTE", e.disputeNo(), e.parentOrderNo(), e.occurredAt());
        }
    }

    @ApplicationModuleListener
    void on(EarlyFraudWarningReceived e) {
        if (e.userId() != null && guard.firstTime(e.eventId(), "user.chargebackRisk.efw")) {
            record(e.userId(), "EFW", e.warningId(), e.parentOrderNo(), e.occurredAt());
        }
    }

    private void record(long userId, String kind, String refNo, String parentOrderNo, Instant at) {
        LocalDateTime now = utc(clock.instant());
        int n = jdbc.sql(
                        "INSERT IGNORE INTO chargeback_risk_event (id, user_id, kind, ref_no, parent_order_no, occurred_at,"
                                + " created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(ids.nextId(), userId, kind, refNo, parentOrderNo, at == null ? now : utc(at), now)
                .update();
        if (n == 1) {
            log.warn("chargeback risk recorded: user={} kind={} ref={}", userId, kind, refNo);
        }
    }

    /** 买家当前的拒付风险（窗口内事件读时计分）。 */
    ChargebackRiskRules.Result assess(long buyerId) {
        LocalDateTime since =
                utc(clock.instant().minus(Duration.ofDays(config.getInt("risk.chargeback.window-days", 365))));
        List<ChargebackRiskRules.Event> events = jdbc.sql(
                        "SELECT kind, parent_order_no, ref_no FROM chargeback_risk_event WHERE user_id = ? AND occurred_at >= ?")
                .params(buyerId, since)
                .query((rs, i) -> new ChargebackRiskRules.Event(
                        rs.getString("kind"), rs.getString("parent_order_no"), rs.getString("ref_no")))
                .list();
        return ChargebackRiskRules.score(events, weights());
    }

    ChargebackRiskRules.Weights weights() {
        return new ChargebackRiskRules.Weights(
                config.getInt("risk.chargeback.dispute-weight", 60),
                config.getInt("risk.chargeback.efw-weight", 35),
                config.getInt("risk.chargeback.challenge-score", 65),
                config.getInt("risk.chargeback.block-score", 75));
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
