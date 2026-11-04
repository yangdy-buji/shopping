package com.yuanyuan.trade.domain;

import com.yuanyuan.trade.api.OrderStatus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 召回扫描的判定（纯函数，变更 iteration-5 #68）：一批命中的订单行按所属子单状态分流——
 * 已付款（WAIT_SHIP / SHIPPED / COMPLETED）的登记触达（按子单聚合行）；待支付的父单按 PRODUCT_BLOCKED 关单；已关闭的忽略。
 * 单纯封禁（{@link Kind#BLOCK}，变更 iteration-5 #181）只登记待发货子单（设计“已付款未出库”）：已发货、已完成的不动。
 * 两轮扫描的推进规则也在这里。
 */
public final class RecallScan {

    /** 任务状态。 */
    public enum Status {
        SCANNING,
        NOTIFYING,
        DONE
    }

    /** 任务类型：召回单 / 单纯封禁。 */
    public enum Kind {
        RECALL,
        BLOCK
    }

    public static final int LAST_ROUND = 2;

    private RecallScan() {}

    /** 命中的行。 */
    public record Hit(
            long itemId,
            String orderNo,
            long offerId,
            long userId,
            long sellerId,
            String status,
            String parentOrderNo) {}

    /** 登记触达的子单。 */
    public record Notice(String orderNo, long userId, long sellerId, List<Hit> items) {}

    /**
     * @param notices 已付款子单（含其命中行）
     * @param unpaidParents 待支付父单（去重）
     * @param lastItemId 本批最大 item_id（新游标）；空批为 null
     */
    public record Plan(List<Notice> notices, Set<String> unpaidParents, Long lastItemId) {}

    public static boolean paid(String status) {
        return OrderStatus.WAIT_SHIP.name().equals(status)
                || OrderStatus.SHIPPED.name().equals(status)
                || OrderStatus.COMPLETED.name().equals(status);
    }

    public static Plan plan(List<Hit> hits) {
        return plan(hits, Kind.RECALL);
    }

    public static Plan plan(List<Hit> hits, Kind kind) {
        Map<String, List<Hit>> byOrder = new LinkedHashMap<>();
        Map<String, Hit> first = new LinkedHashMap<>();
        Set<String> unpaid = new LinkedHashSet<>();
        Long last = null;
        for (Hit h : hits) {
            last = last == null ? h.itemId() : Math.max(last, h.itemId());
            if (kind == Kind.BLOCK ? OrderStatus.WAIT_SHIP.name().equals(h.status()) : paid(h.status())) {
                byOrder.computeIfAbsent(h.orderNo(), k -> new ArrayList<>()).add(h);
                first.putIfAbsent(h.orderNo(), h);
            } else if (OrderStatus.WAIT_PAY.name().equals(h.status()) && h.parentOrderNo() != null) {
                unpaid.add(h.parentOrderNo());
            }
        }
        List<Notice> notices = new ArrayList<>();
        byOrder.forEach((orderNo, items) -> {
            Hit f = first.get(orderNo);
            notices.add(new Notice(orderNo, f.userId(), f.sellerId(), List.copyOf(items)));
        });
        return new Plan(notices, unpaid, last);
    }

    /** 扫描完一轮（本批不足一页）后的去向：进入发送。 */
    public static Status afterScanExhausted() {
        return Status.NOTIFYING;
    }

    /**
     * 发送阶段没有待发记录时的去向：第一轮到了补扫时间 → 重新扫描（第 2 轮）；第 2 轮 → DONE；否则保持 NOTIFYING 等补扫。
     *
     * @return 新状态与轮次
     */
    public static Next afterSendDrained(int round, boolean rescanDue) {
        if (round >= LAST_ROUND) {
            return new Next(Status.DONE, round);
        }
        return rescanDue ? new Next(Status.SCANNING, round + 1) : new Next(Status.NOTIFYING, round);
    }

    public record Next(Status status, int round) {}
}
