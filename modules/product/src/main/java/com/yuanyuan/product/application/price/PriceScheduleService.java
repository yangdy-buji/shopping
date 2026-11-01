package com.yuanyuan.product.application.price;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.domain.price.EffectivePrice;
import com.yuanyuan.product.domain.price.EffectivePriceResolver;
import com.yuanyuan.product.domain.price.PriceLine;
import com.yuanyuan.product.domain.price.PriceStatus;
import com.yuanyuan.product.infrastructure.price.OfferPriceMapper;
import com.yuanyuan.product.infrastructure.price.OfferPriceRow;
import com.yuanyuan.product.infrastructure.price.PriceStore;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 价格到点（专题“超时与定时任务”：截止时间以 offer_price.start_at / end_at 为准，扫表 + 读时判定）。
 * 取价本身按窗口读时判定，本任务只维护 status、追加变更日志（来源 SCHEDULE，价格版本 +1）并发 PriceChanged：
 * <ul>
 *   <li>SCHEDULED 且 start_at ≤ now → ACTIVE；REGULAR / SALE 发事件（若整个窗口已过去则直接 EXPIRED，不发事件）
 *   <li>ACTIVE 且 end_at ≤ now → EXPIRED；只有 SALE 结束发事件（REGULAR 被截断的旧行由新行开始时发事件；MSRP 核验到期、COST 不发）
 * </ul>
 * 游标 (时间, id) 升序翻页，每批 200、每轮最多 5000；每行独立事务，条件更新（status + version）保证重复触发不重复处理。
 */
@Service
public class PriceScheduleService {

    private static final Logger log = LoggerFactory.getLogger(PriceScheduleService.class);
    static final int BATCH = 200;
    static final int MAX_PER_RUN = 5000;
    /** 定时任务写日志的操作人（系统）。 */
    static final long SYSTEM = 0L;

    private final OfferPriceMapper prices;
    private final PriceStore store;
    private final PriceWriter writer;
    private final TransactionTemplate tx;

    PriceScheduleService(OfferPriceMapper prices, PriceStore store, PriceWriter writer, TransactionTemplate tx) {
        this.prices = prices;
        this.store = store;
        this.writer = writer;
        this.tx = tx;
    }

    /** @return 本轮处理的行数 */
    public int runDue(Instant now) {
        return scan(PriceStatus.SCHEDULED, "start_at", now) + scan(PriceStatus.ACTIVE, "end_at", now);
    }

    private int scan(PriceStatus status, String column, Instant now) {
        int handled = 0;
        LocalDateTime cursorAt = null;
        long cursorId = 0;
        LocalDateTime due = PriceStore.utc(now);
        while (handled < MAX_PER_RUN) {
            LocalDateTime ca = cursorAt;
            long cid = cursorId;
            QueryWrapper<OfferPriceRow> q = new QueryWrapper<OfferPriceRow>()
                    .select("id", column)
                    .eq("status", status.name())
                    .le(column, due);
            if (ca != null) {
                q.and(w -> w.gt(column, ca).or(o -> o.eq(column, ca).gt("id", cid)));
            }
            List<OfferPriceRow> batch =
                    prices.selectList(q.orderByAsc(column).orderByAsc("id").last("LIMIT " + BATCH));
            if (batch.isEmpty()) {
                break;
            }
            for (OfferPriceRow key : batch) {
                try {
                    Boolean done = tx.execute(
                            s -> status == PriceStatus.SCHEDULED ? activate(key.id, now) : expire(key.id, now));
                    if (Boolean.TRUE.equals(done)) {
                        handled++;
                    }
                } catch (RuntimeException e) {
                    // 单条隔离：失败记日志后跳过，下一轮重扫
                    log.warn("price schedule failed for offer_price {}: {}", key.id, e.toString());
                }
            }
            OfferPriceRow last = batch.getLast();
            cursorAt = column.equals("start_at") ? last.startAt : last.endAt;
            cursorId = last.id;
            if (batch.size() < BATCH) {
                break;
            }
        }
        return handled;
    }

    /** SCHEDULED → ACTIVE（窗口已整体过去则 EXPIRED）。已处理返回 false。 */
    boolean activate(long id, Instant now) {
        OfferPriceRow row = prices.selectById(id);
        if (row == null || !PriceStatus.SCHEDULED.name().equals(row.status)) {
            return false;
        }
        PriceLine line = PriceStore.toLine(row);
        if (line.startAt() == null || line.startAt().isAfter(now)) {
            return false;
        }
        if (line.endAt() != null && !line.endAt().isAfter(now)) {
            store.update(row, now, w -> w.set("status", PriceStatus.EXPIRED.name()));
            return true;
        }
        store.update(row, now, w -> w.set("status", PriceStatus.ACTIVE.name()));
        if (line.type() == PriceType.REGULAR || line.type() == PriceType.SALE) {
            List<PriceLine> lines =
                    PriceStore.toLines(store.rows(row.offerId, line.startAt().minusMillis(1)));
            Money old = line.type() == PriceType.REGULAR
                    ? EffectivePriceResolver.pick(
                                    lines, PriceType.REGULAR, line.startAt().minusMillis(1))
                            .map(PriceLine::amount)
                            .orElse(null)
                    : unitAt(lines, line.startAt().minusMillis(1));
            writer.recordEffective(
                    row.offerId,
                    row.productId,
                    row.sellerId,
                    line.type(),
                    old,
                    line.amount(),
                    line.startAt(),
                    ChangeSource.SCHEDULE,
                    null,
                    row.createdBy,
                    "scheduled price started",
                    now);
        }
        return true;
    }

    /** ACTIVE 且已到 end_at → EXPIRED；限时价结束发事件（新价 = 结束时刻的有效单价）。 */
    boolean expire(long id, Instant now) {
        OfferPriceRow row = prices.selectById(id);
        if (row == null || !PriceStatus.ACTIVE.name().equals(row.status)) {
            return false;
        }
        PriceLine line = PriceStore.toLine(row);
        if (line.endAt() == null || line.endAt().isAfter(now)) {
            return false;
        }
        store.update(row, now, w -> w.set("status", PriceStatus.EXPIRED.name()));
        if (line.type() == PriceType.SALE) {
            Money after = unitAt(PriceStore.toLines(store.rows(row.offerId, line.endAt())), line.endAt());
            if (after != null) {
                writer.recordEffective(
                        row.offerId,
                        row.productId,
                        row.sellerId,
                        PriceType.SALE,
                        line.amount(),
                        after,
                        line.endAt(),
                        ChangeSource.SCHEDULE,
                        null,
                        SYSTEM,
                        "sale ended",
                        now);
            }
        }
        return true;
    }

    private static Money unitAt(List<PriceLine> lines, Instant at) {
        return EffectivePriceResolver.resolve(0, 0, lines, null, 0, at)
                .map(EffectivePrice::unitPrice)
                .orElse(null);
    }
}
