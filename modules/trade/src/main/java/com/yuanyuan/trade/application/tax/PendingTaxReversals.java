package com.yuanyuan.trade.application.tax;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.trade.infrastructure.TaxRecalcMapper;
import com.yuanyuan.trade.infrastructure.TaxRecalcRow;
import com.yuanyuan.trade.infrastructure.TaxReversePendingMapper;
import com.yuanyuan.trade.infrastructure.TaxReversePendingRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 税务冲回的统一入口（售后退款、拒付败诉）。正常子单直接调税务渠道冲回；降级估算税的子单在补算提交（order_tax_recalc COMMITTED）之前
 * 没有税务交易可冲：先把这次冲回记成待办（order_tax_reverse_pending），补算提交后由 {@link TaxRecalcService} 补发。
 *
 * <p>原先这种情况只打日志留人工对账，而补算随后照常全额提交，已退的部分多报税且不再冲回（全局 review 2026-12-19 C-04，变更 iteration-5 #1028）。
 * 补发仍以 refNo 为幂等键（渠道层去重），所以监听器与补算任务同时补发同一条是安全的。单条补发失败留在待办里下一轮再试，
 * 超过 {@code trade.tax-reverse-pending.max-attempts}（默认 10）次转 FAILED 并打 ERROR 日志，交人工处理。
 */
@Service
public class PendingTaxReversals {

    private static final Logger log = LoggerFactory.getLogger(PendingTaxReversals.class);

    static final String MAX_ATTEMPTS_KEY = "trade.tax-reverse-pending.max-attempts";
    static final int DEFAULT_MAX_ATTEMPTS = 10;
    private static final int SWEEP_BATCH = 200;

    /** 待办里的一行冲回（金额存字符串，带币种）。 */
    record StoredLine(String lineRef, String taxable, String tax, String currency) {}

    private final TaxReversePendingMapper pending;
    private final TaxRecalcMapper recalc;
    private final TaxProvider tax;
    private final SysConfig config;
    private final IdGenerator ids;
    private final Clock clock;

    public PendingTaxReversals(
            TaxReversePendingMapper pending,
            TaxRecalcMapper recalc,
            TaxProvider tax,
            SysConfig config,
            IdGenerator ids,
            Clock clock) {
        this.pending = pending;
        this.recalc = recalc;
        this.tax = tax;
        this.config = config;
        this.ids = ids;
        this.clock = clock;
    }

    /** 冲回一张子单的税：估算税且补算未提交时记待办，否则直接冲回（渠道失败照旧抛出，由调用方的事件重试）。 */
    public void reverseOrDefer(TradeOrderRow order, String refNo, List<TaxProvider.TaxReverseLine> lines) {
        if (!Boolean.TRUE.equals(order.taxEstimated) || committed(order.orderNo)) {
            tax.reverse(order.orderNo, refNo, lines);
            return;
        }
        LocalDateTime now = now();
        TaxReversePendingRow row = new TaxReversePendingRow();
        row.id = ids.nextId();
        row.orderNo = order.orderNo;
        row.refNo = refNo;
        row.linesJson = TradeJson.write(lines.stream()
                .map(l -> new StoredLine(
                        l.lineRef(),
                        l.taxableAmount().amount().toPlainString(),
                        l.taxAmount().amount().toPlainString(),
                        l.taxableAmount().currency().getCurrencyCode()))
                .toList());
        row.createdAt = now;
        row.updatedAt = now;
        pending.defer(row);
        log.info("tax reverse deferred until estimated tax is committed: order={}, ref={}", order.orderNo, refNo);
        // 登记与补算提交并发：提交先完成的话它那次补发看不到这一行，这里补一次（否则要等下一轮任务）
        if (committed(order.orderNo)) {
            flush(order.orderNo);
        }
    }

    /** 补发一张子单的全部待办冲回（补算提交之后调用）；返回成功条数。单条失败不影响其他。 */
    public int flush(String orderNo) {
        int done = 0;
        for (TaxReversePendingRow row : pending.pendingOf(orderNo)) {
            LocalDateTime now = now();
            try {
                tax.reverse(row.orderNo, row.refNo, lines(row));
                done += pending.markDone(row.id, now);
            } catch (RuntimeException e) {
                int max = config.getInt(MAX_ATTEMPTS_KEY, DEFAULT_MAX_ATTEMPTS);
                boolean giveUp = (row.attempts == null ? 0 : row.attempts) + 1 >= max;
                pending.markAttemptFailed(row.id, giveUp ? "FAILED" : "PENDING", truncate(e.getMessage()), now);
                if (giveUp) {
                    log.error(
                            "deferred tax reverse failed {} times, reconcile manually: order={}, ref={}",
                            max,
                            row.orderNo,
                            row.refNo,
                            e);
                } else {
                    log.warn("deferred tax reverse failed, will retry: order={}, ref={}", row.orderNo, row.refNo, e);
                }
            }
        }
        return done;
    }

    /** 扫一遍补算已提交、冲回还没补发的子单（补算任务每轮收尾时调用：覆盖上一轮失败的与并发漏掉的）。 */
    public int flushCommitted() {
        int done = 0;
        for (String orderNo : pending.ordersReadyToFlush(SWEEP_BATCH)) {
            done += flush(orderNo);
        }
        return done;
    }

    private boolean committed(String orderNo) {
        TaxRecalcRow r = recalc.selectOne(new QueryWrapper<TaxRecalcRow>().eq("order_no", orderNo));
        return r != null && "COMMITTED".equals(r.status);
    }

    static List<TaxProvider.TaxReverseLine> lines(TaxReversePendingRow row) {
        return List.of(TradeJson.read(row.linesJson, StoredLine[].class)).stream()
                .map(l -> {
                    Currency c = Currency.getInstance(l.currency());
                    return new TaxProvider.TaxReverseLine(l.lineRef(), Money.of(l.taxable(), c), Money.of(l.tax(), c));
                })
                .toList();
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() <= 255 ? s : s.substring(0, 255);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
