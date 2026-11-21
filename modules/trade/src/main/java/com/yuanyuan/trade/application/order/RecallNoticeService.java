package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.events.trade.OrderRecallRefundRequired;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.TradeRecallApi;
import com.yuanyuan.trade.domain.RecallScan;
import com.yuanyuan.trade.domain.RecallScan.Hit;
import com.yuanyuan.trade.domain.RecallScan.Kind;
import com.yuanyuan.trade.domain.RecallScan.Next;
import com.yuanyuan.trade.domain.RecallScan.Notice;
import com.yuanyuan.trade.domain.RecallScan.Plan;
import com.yuanyuan.trade.infrastructure.RecallNoticeMapper;
import com.yuanyuan.trade.infrastructure.RecallNoticeMapper.ItemRow;
import com.yuanyuan.trade.infrastructure.RecallNoticeMapper.NoticeRow;
import com.yuanyuan.trade.infrastructure.RecallNoticeMapper.ScanRow;
import com.yuanyuan.trade.infrastructure.RecallNoticeMapper.TaskRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 召回触达（设计“交易 / 订阅 ProductRecallOpened”“超时与定时任务 / 召回通知分批发送”，变更 iteration-5 #68）：
 * <ol>
 *   <li>{@link #open}：登记任务（幂等），补扫时间 = 现在 + trade.recall.rescan-delay（默认 PT30M，长于付款时限）</li>
 *   <li>{@link #runOnce}：扫描阶段按 item_id 游标每批 trade.recall.scan-batch（默认 500）行，已付款子单登记触达、待支付父单在事务外按
 *       PRODUCT_BLOCKED 关单（先 tryClose；支付处理中则顺延，付款成功的由补扫补上）；扫完进入发送阶段，每批
 *       trade.recall.send-batch（默认 200）个子单逐个发 OrderRecallRefundRequired（与标记 SENT 同一事务，事件发布登记保证送达）；
 *       发完后第 1 轮等到补扫时间再扫第 2 轮，第 2 轮发完即 DONE</li>
 * </ol>
 * 每步独立短事务、按 version 条件推进，任务（trade.recall-notice）与运营“立即推进”并发时只有一个生效。
 *
 * <p>单纯封禁（ProductChanged(BLOCKED)，设计“交易 / 消费的事件”，变更 iteration-5 #181）复用同一套扫描与两轮推进（{@link #openBlock}，任务键
 * {@link #blockKey}）：待支付的关单，待发货的子单发 OrderRecallRefundRequired（reason = PRODUCT_BLOCKED、无 recallNo，不发召回通知）。
 */
@Service
public class RecallNoticeService implements TradeRecallApi {

    private static final Logger log = LoggerFactory.getLogger(RecallNoticeService.class);

    private final RecallNoticeMapper mapper;
    private final OrderCloseService closer;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final SysConfig config;
    private final Clock clock;

    /** 单纯封禁的任务键（recall_notice_task.recall_no，VARCHAR(32)）；同一封禁事件重投得到同一个键。 */
    public static String blockKey(long productId, int version) {
        return "BLK" + productId + "-" + version;
    }

    RecallNoticeService(
            RecallNoticeMapper mapper,
            OrderCloseService closer,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            SysConfig config,
            Clock clock) {
        this.mapper = mapper;
        this.closer = closer;
        this.events = events;
        this.tx = tx;
        this.config = config;
        this.clock = clock;
    }

    /** 登记召回任务（ProductRecallOpened）；已登记返回 false。 */
    public boolean open(String recallNo, List<Long> productIds, List<Long> offerIds, String remedy, String title) {
        return insert(recallNo, Kind.RECALL, productIds, offerIds, remedy, title);
    }

    /** 登记单纯封禁任务（ProductChanged(BLOCKED)）；已登记返回 false。 */
    public boolean openBlock(String key, long productId) {
        return insert(key, Kind.BLOCK, List.of(productId), List.of(), "", "");
    }

    private boolean insert(
            String recallNo, Kind kind, List<Long> productIds, List<Long> offerIds, String remedy, String title) {
        LocalDateTime now = now();
        Duration delay = config.getDuration("trade.recall.rescan-delay", Duration.ofMinutes(30));
        return mapper.insertTask(
                        recallNo,
                        kind.name(),
                        TradeJson.write(productIds == null ? List.of() : productIds),
                        TradeJson.write(offerIds == null ? List.of() : offerIds),
                        remedy,
                        title == null ? "" : title,
                        now.plus(delay),
                        now)
                == 1;
    }

    /** 全部未完成任务各推进一轮（定时任务）。 */
    public int runAll() {
        int n = 0;
        for (String recallNo : mapper.activeTasks(50)) {
            JobRound.item();
            try {
                runOnce(recallNo);
                n++;
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn("recall notice round failed, will retry: recall={}", recallNo, e);
            }
        }
        return n;
    }

    /**
     * 推进一轮：扫描阶段扫到本轮结束（每次最多 maxBatches 批），发送阶段发一批；返回推进后的任务。
     */
    public TaskRow runOnce(String recallNo) {
        TaskRow t = mapper.task(recallNo);
        if (t == null || RecallScan.Status.DONE.name().equals(t.status)) {
            return t;
        }
        int maxBatches = config.getInt("trade.recall.scan-max-batches", 20);
        for (int i = 0; i < maxBatches && RecallScan.Status.SCANNING.name().equals(t.status); i++) {
            if (!scanBatch(t)) {
                break; // 并发推进
            }
            t = mapper.task(recallNo);
        }
        if (RecallScan.Status.NOTIFYING.name().equals(t.status)) {
            sendBatch(t);
            t = mapper.task(recallNo);
        }
        return t;
    }

    /** 扫一批；返回是否推进成功（false = 被并发推进）。 */
    private boolean scanBatch(TaskRow t) {
        int batch = config.getInt("trade.recall.scan-batch", 500);
        List<Long> productIds = orPlaceholder(TradeJson.readLongs(t.productIds));
        List<Long> offerIds = orPlaceholder(TradeJson.readLongs(t.offerIds));
        List<ScanRow> rows = mapper.scan(productIds, offerIds, t.cursorItemId, batch);
        Plan plan = RecallScan.plan(
                rows.stream()
                        .map(r -> new Hit(
                                r.itemId, r.orderNo, r.offerId, r.userId, r.sellerId, r.status, r.parentOrderNo))
                        .toList(),
                Kind.valueOf(t.kind));
        boolean exhausted = rows.size() < batch;
        long cursor = plan.lastItemId() == null ? t.cursorItemId : plan.lastItemId();
        String status = exhausted ? RecallScan.afterScanExhausted().name() : t.status;
        Boolean ok = tx.execute(s -> {
            LocalDateTime now = now();
            if (mapper.advance(t.recallNo, t.version, status, t.scanRound, exhausted ? 0 : cursor, 0, now) == 0) {
                return false;
            }
            for (Notice n : plan.notices()) {
                mapper.insertNotice(t.recallNo, n.orderNo(), n.userId(), n.sellerId(), now);
                for (Hit h : n.items()) {
                    mapper.insertItem(t.recallNo, h.itemId(), h.orderNo(), h.offerId(), now);
                }
            }
            return true;
        });
        if (!Boolean.TRUE.equals(ok)) {
            return false;
        }
        int closed = 0;
        for (String parent : plan.unpaidParents()) {
            try {
                if (closer.close(parent, CloseReason.PRODUCT_BLOCKED, OperatorType.SYSTEM, null)
                        == OrderCloseService.Result.CLOSED) {
                    closed++;
                }
            } catch (RuntimeException e) {
                log.warn("recall close of unpaid order failed: recall={} parent={}", t.recallNo, parent, e);
            }
        }
        if (closed > 0) {
            int delta = closed;
            tx.executeWithoutResult(s -> {
                TaskRow cur = mapper.task(t.recallNo);
                mapper.advance(cur.recallNo, cur.version, cur.status, cur.scanRound, cur.cursorItemId, delta, now());
            });
        }
        return true;
    }

    /** 发一批：逐个子单发 OrderRecallRefundRequired 并标记 SENT（同一事务）；没有待发时按轮次推进。 */
    private void sendBatch(TaskRow t) {
        int batch = config.getInt("trade.recall.send-batch", 200);
        List<NoticeRow> pending = mapper.pending(t.recallNo, batch);
        if (pending.isEmpty()) {
            boolean due = !now().isBefore(t.rescanAt);
            Next next = RecallScan.afterSendDrained(t.scanRound, due);
            if (!next.status().name().equals(t.status) || next.round() != t.scanRound) {
                tx.executeWithoutResult(
                        s -> mapper.advance(t.recallNo, t.version, next.status().name(), next.round(), 0, 0, now()));
            }
            return;
        }
        for (NoticeRow n : pending) {
            tx.executeWithoutResult(s -> send(t, n));
        }
        tx.executeWithoutResult(s -> mapper.advance(t.recallNo, t.version, t.status, t.scanRound, 0, 0, now()));
    }

    private void send(TaskRow t, NoticeRow n) {
        List<ItemRow> items = mapper.items(t.recallNo, n.orderNo);
        String eventId = UUID.randomUUID().toString();
        if (mapper.markSent(t.recallNo, n.orderNo, eventId, now()) == 0) {
            return; // 已由并发推进发出
        }
        boolean recall = Kind.valueOf(t.kind) == Kind.RECALL;
        events.publishEvent(new OrderRecallRefundRequired(
                eventId,
                n.orderNo,
                clock.instant(),
                n.userId,
                n.sellerId,
                items.stream().map(i -> i.offerId).distinct().toList(),
                items.stream().map(i -> i.itemId).toList(),
                recall ? "PRODUCT_RECALL" : "PRODUCT_BLOCKED",
                recall ? t.recallNo : null,
                recall ? t.remedy : null,
                recall ? t.title : null,
                n.bizCode));
    }

    @Override
    public RecallProgressView progress(String recallNo) {
        TaskRow t = mapper.task(recallNo);
        if (t == null) {
            return new RecallProgressView(recallNo, "PENDING", 0, 0, 0, 0, 0, 0, null, null);
        }
        return new RecallProgressView(
                recallNo,
                t.status,
                t.scanRound,
                mapper.countOrders(recallNo),
                mapper.countItems(recallNo),
                mapper.countSent(recallNo),
                mapper.countBuyersSent(recallNo),
                t.closedUnpaid,
                instant(t.rescanAt),
                instant(t.lastRunAt));
    }

    @Override
    public RecallProgressView advance(String recallNo) {
        runOnce(recallNo);
        return progress(recallNo);
    }

    private static List<Long> orPlaceholder(List<Long> ids) {
        return ids == null || ids.isEmpty() ? List.of(-1L) : ids;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
