package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.ActorType;
import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.GiftResult;
import com.yuanyuan.aftersale.domain.AftersaleTransitions;
import com.yuanyuan.aftersale.infrastructure.AftersaleLineMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleMiscMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleOrderMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.EvidenceRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.LogRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 售后单仓储：聚合读取、按版本条件更新、状态迁移（同事务写 aftersale_log 并发布 AftersaleStatusChanged）。
 * 所有状态变更都经 {@link #move}，迁移规则见 {@link AftersaleTransitions}。
 */
@Component
class AftersaleStore {

    private static final Logger log = LoggerFactory.getLogger(AftersaleStore.class);

    final AftersaleOrderMapper orders;
    final AftersaleLineMapper lines;
    final AftersaleMiscMapper misc;
    private final AftersaleSupport s;

    AftersaleStore(
            AftersaleOrderMapper orders, AftersaleLineMapper lines, AftersaleMiscMapper misc, AftersaleSupport s) {
        this.orders = orders;
        this.lines = lines;
        this.misc = misc;
        this.s = s;
    }

    /** 操作人。 */
    record Actor(ActorType type, Long id) {
        static final Actor SYSTEM = new Actor(ActorType.SYSTEM, null);

        static Actor buyer(long id) {
            return new Actor(ActorType.BUYER, id);
        }

        static Actor seller(long id) {
            return new Actor(ActorType.SELLER, id);
        }

        static Actor platform(long id) {
            return new Actor(ActorType.PLATFORM, id);
        }
    }

    /** 售后单聚合（行、赠品与退货物流随单读取）。 */
    static final class Agg {
        final OrderRow o;
        List<ItemRow> items;
        List<GiftRow> gifts;
        ReturnShipmentRow shipment;
        /** 本次处理中从售后单移除的行（拦截失败），随之后的 AftersaleStatusChanged 带给交易恢复行汇总（cn-#69）。 */
        List<Long> released = List.of();

        Agg(OrderRow o, List<ItemRow> items, List<GiftRow> gifts, ReturnShipmentRow shipment) {
            this.o = o;
            this.items = items;
            this.gifts = gifts;
            this.shipment = shipment;
        }

        AftersaleStatus status() {
            return AftersaleStatus.valueOf(o.status);
        }

        String no() {
            return o.aftersaleNo;
        }

        List<Long> itemIds() {
            return items.stream().map(i -> i.itemId).toList();
        }
    }

    Agg find(String no) {
        OrderRow o = orders.find(no);
        return o == null ? null : assemble(o);
    }

    Agg get(String no) {
        Agg a = find(no);
        if (a == null) {
            throw new BizException(AftersaleError.AFTERSALE_NOT_FOUND);
        }
        return a;
    }

    /** 行锁读取（SELECT … FOR UPDATE），须在事务内。 */
    Agg lock(String no) {
        OrderRow o = orders.lock(no);
        if (o == null) {
            throw new BizException(AftersaleError.AFTERSALE_NOT_FOUND);
        }
        return assemble(o);
    }

    private Agg assemble(OrderRow o) {
        return new Agg(o, lines.items(o.aftersaleNo), lines.gifts(o.aftersaleNo), misc.shipment(o.aftersaleNo));
    }

    /** 按读取时的 version 保存；被并发修改时抛 AFTERSALE_STATE_INVALID。 */
    void save(OrderRow o) {
        o.updatedAt = s.nowUtc();
        if (orders.updateByVersion(o) == 0) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "concurrentUpdate", o.aftersaleNo));
        }
        o.version = o.version + 1;
    }

    void move(
            Agg a,
            AftersaleStatus to,
            String subNode,
            Instant deadline,
            Actor actor,
            AftersaleAction action,
            String content) {
        move(a, to, subNode, deadline, actor, action, content, null);
    }

    /**
     * 状态迁移：校验迁移表 → 更新状态、细分节点与节点截止时间（终态清空并记 finished_at）→ 条件更新 → 日志 → AftersaleStatusChanged。
     *
     * @param inspectResult 由验收引起的迁移带上验收结果（用户风控据 MISMATCH 计滥用）
     */
    void move(
            Agg a,
            AftersaleStatus to,
            String subNode,
            Instant deadline,
            Actor actor,
            AftersaleAction action,
            String content,
            String inspectResult) {
        move(a, to, subNode, deadline, actor, action, content, inspectResult, null);
    }

    /**
     * @param mergeIntoLogId 非空时把迁移写进这条已有日志（同一次操作只留一行时间线，变更 iteration-5 #770），不再另插一行
     */
    void move(
            Agg a,
            AftersaleStatus to,
            String subNode,
            Instant deadline,
            Actor actor,
            AftersaleAction action,
            String content,
            String inspectResult,
            Long mergeIntoLogId) {
        AftersaleStatus from = a.status();
        AftersaleTransitions.check(from, to);
        OrderRow o = a.o;
        o.status = to.name();
        o.subNode = subNode == null ? "*" : subNode;
        boolean fin = AftersaleTransitions.isFinal(to);
        o.nodeDeadlineAt = fin ? null : AftersaleSupport.utc(deadline);
        if (fin) {
            o.finishedAt = s.nowUtc();
        }
        save(o);
        if (mergeIntoLogId != null) {
            misc.setLogTransition(mergeIntoLogId, from.name(), to.name());
        } else {
            log(o.aftersaleNo, actor, action, from.name(), to.name(), content, null, true);
        }
        s.publisher.publishEvent(statusChanged(a, from.name(), inspectResult));
    }

    /** 不改状态的节点更新（细分节点 / 截止时间），同样按版本保存。 */
    void touchNode(Agg a, String subNode, Instant deadline) {
        a.o.subNode = subNode == null ? "*" : subNode;
        a.o.nodeDeadlineAt = AftersaleSupport.utc(deadline);
        save(a.o);
    }

    AftersaleStatusChanged statusChanged(Agg a, String from, String inspectResult) {
        OrderRow o = a.o;
        return new AftersaleStatusChanged(
                DomainEvent.newEventId(),
                o.aftersaleNo,
                s.now(),
                o.aftersaleNo,
                o.orderNo,
                o.userId,
                o.sellerId,
                o.type,
                from,
                o.status,
                a.itemIds(),
                AftersaleSupport.instant(o.nodeDeadlineAt),
                o.returnMethod,
                inspectResult,
                o.systemTrigger,
                o.bizCode,
                a.released);
    }

    void log(
            String no,
            Actor actor,
            AftersaleAction action,
            String from,
            String to,
            String content,
            Money proposed,
            boolean visibleToBuyer) {
        LogRow r = new LogRow();
        r.id = s.id();
        r.aftersaleNo = no;
        r.actorType = actor.type().name();
        r.actorId = actor.id();
        r.action = action.name();
        r.fromStatus = from;
        r.toStatus = to;
        r.content = content == null ? null : truncate(content, 2000);
        r.proposedAmount = proposed == null ? null : proposed.amount();
        r.visibleToBuyer = visibleToBuyer;
        r.createdAt = s.nowUtc();
        misc.insertLog(r);
    }

    long logId(String no, Actor actor, AftersaleAction action, String content, Money proposed, boolean visible) {
        LogRow r = new LogRow();
        r.id = s.id();
        r.aftersaleNo = no;
        r.actorType = actor.type().name();
        r.actorId = actor.id();
        r.action = action.name();
        r.content = content == null ? null : truncate(content, 2000);
        r.proposedAmount = proposed == null ? null : proposed.amount();
        r.visibleToBuyer = visible;
        r.createdAt = s.nowUtc();
        misc.insertLog(r);
        return r.id;
    }

    /** 买家不寄回任何东西时（仅退款、免退货），须退赠品按保留并扣款处理。 */
    void keepAllGifts(Agg a) {
        for (GiftRow g : a.gifts) {
            if (GiftResult.PENDING.name().equals(g.result)
                    && GiftHandling.RETURN.name().equals(g.handling)) {
                g.handling = GiftHandling.KEEP_DEDUCT.name();
                lines.updateGift(g.id, g.handling, g.result, s.nowUtc());
            }
        }
    }

    /** 凭证文件登记（关联到时间线日志）；mime 按扩展名推断，空键忽略。 */
    void addEvidence(String no, Long logId, Actor actor, String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        EvidenceRow e = new EvidenceRow();
        e.id = s.id();
        e.aftersaleNo = no;
        e.logId = logId;
        e.uploaderType = actor.type().name();
        e.fileKey = truncate(key, 255);
        e.mimeType = key.endsWith(".mp4") ? "video/mp4" : key.endsWith(".png") ? "image/png" : "image/jpeg";
        e.createdAt = s.nowUtc();
        misc.insertEvidence(e);
    }

    void warnIllegal(String what, Agg a) {
        log.warn("illegal_transition aftersale={} status={} event={}", a.no(), a.o.status, what);
    }

    /** 按列宽截断；空值原样返回（说明、备注等列可空）。 */
    static String truncate(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }
}
