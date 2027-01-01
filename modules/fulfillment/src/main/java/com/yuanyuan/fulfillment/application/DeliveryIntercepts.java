package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.events.fulfillment.InterceptLineOutcome;
import com.yuanyuan.events.fulfillment.InterceptResult;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLine;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLineResult;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.InterceptMapper;
import com.yuanyuan.fulfillment.infrastructure.InterceptRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 发货单拦截与直发取消回报（从 {@link DeliveryControl} 拆出，iteration-5 #886；事务在 DeliveryControl 的入口方法上）。 */
@Component
class DeliveryIntercepts {

    private static final Logger log = LoggerFactory.getLogger(DeliveryIntercepts.class);

    private final FulfillmentStore s;
    private final ShipmentProgress progress;
    private final InterceptMapper intercepts;
    private final DropshipSupply dropship;
    private final DeliverySettler settler;
    private final PickupShelfChecks shelf;
    private final InstantDispatchStore riders;

    DeliveryIntercepts(
            FulfillmentStore s,
            ShipmentProgress progress,
            InterceptMapper intercepts,
            DropshipSupply dropship,
            DeliverySettler settler,
            PickupShelfChecks shelf,
            InstantDispatchStore riders) {
        this.s = s;
        this.progress = progress;
        this.intercepts = intercepts;
        this.dropship = dropship;
        this.settler = settler;
        this.shelf = shelf;
        this.riders = riders;
    }

    /**
     * 按行拦截未出库数量（履约“拦截”）：逐张发货单从未发数量（数量 − 已发 − 已拦截）扣减，已出库（含挂交接批次）的数量返回失败（OUTBOUND）；
     * 有面单的发货单作废未出库面单，剩余未拦截行回到待打单（有售后暂停时等恢复后再打）；整张扣完转 INTERCEPTED（已有部分发出的转 SHIPPED）。
     * 结果同步确定并立即发 InterceptResult，随后重算子单（可能补发 OrderShipped）。幂等键 aftersaleNo。
     */
    InterceptResultView intercept(InterceptCommand cmd) {
        if (cmd == null || cmd.aftersaleNo() == null || cmd.orderNo() == null || cmd.lines() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        InterceptRow prior = intercepts.selectById(cmd.aftersaleNo());
        if (prior != null) {
            return FulfillmentStore.JSON.readValue(prior.result, InterceptResultView.class);
        }
        if (s.deliveriesOf(cmd.orderNo()).isEmpty()) {
            // 付款后发货单由 OrderPaid 监听异步生成：还没生成时若按 NOT_FOUND 判拦截失败，售后关闭不退款，随后发货单照常生成并发货。
            // 抛可重试的冲突，什么都不记（不写 delivery_intercept），发货单生成后重来即可正常拦截
            throw new BizException(FulfillmentError.FUL_DELIVERY_NOT_READY);
        }
        List<DeliveryOrderRow> ds = s.deliveriesOf(cmd.orderNo()).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .map(d -> s.deliveryForUpdate(d.deliveryNo))
                .toList();
        // 直发且已交给供应链（平台 SPI S6）：先请供应链取消采购单；已提交的异步出结果（pending），部分取消不支持
        DropshipIntercept dropshipDecision = dropshipIntercept(cmd, ds);
        if (dropshipDecision == DropshipIntercept.PENDING) {
            InterceptResultView pending = new InterceptResultView(true, List.of(), List.of());
            saveIntercept(cmd.aftersaleNo(), cmd.orderNo(), pending);
            return pending;
        }
        if (shelf.defer(cmd.aftersaleNo(), ds)) {
            // 自助取件的包裹可能已被拿走：等店员确认（resolveShelfCheck），申请的行先记在待定结果里
            InterceptResultView pending = new InterceptResultView(true, failed(cmd.lines(), "SHELF_CHECK"), List.of());
            saveIntercept(cmd.aftersaleNo(), cmd.orderNo(), pending);
            return pending;
        }
        if (riders.deferCancel(cmd.aftersaleNo(), ds)) {
            // 已经叫了骑手：先撤回骑手，以服务商的结果为准（InstantRiders），申请的行先记在待定结果里
            InterceptResultView pending = new InterceptResultView(true, failed(cmd.lines(), "RIDER_CHECK"), List.of());
            saveIntercept(cmd.aftersaleNo(), cmd.orderNo(), pending);
            return pending;
        }
        Map<String, Set<Long>> touched = new LinkedHashMap<>();
        List<InterceptLineResult> results = dropshipDecision == DropshipIntercept.REJECTED
                ? rejectAll(cmd.lines(), ds)
                : cut(cmd.lines(), ds, touched);
        List<String> voided = new ArrayList<>();
        for (String deliveryNo : touched.keySet()) {
            voided.addAll(settler.settleAfterCut(s.delivery(deliveryNo), DeliveryStatus.INTERCEPTED.name()));
        }
        InterceptResultView view = new InterceptResultView(false, results, voided);
        saveIntercept(cmd.aftersaleNo(), cmd.orderNo(), view);
        publishIntercept(cmd.aftersaleNo(), cmd.orderNo(), results);
        progress.recompute(cmd.orderNo());
        return view;
    }

    /** 按行从未发数量扣减（逐张发货单），已出库的数量记失败（OUTBOUND），没有该行记 NOT_FOUND；touched 收集扣减过的发货单与行。 */
    private List<InterceptLineResult> cut(
            List<InterceptLine> lines, List<DeliveryOrderRow> ds, Map<String, Set<Long>> touched) {
        List<InterceptLineResult> results = new ArrayList<>();
        for (InterceptLine line : lines) {
            BigDecimal want = line.quantity().value();
            BigDecimal got = BigDecimal.ZERO;
            boolean found = false;
            for (DeliveryOrderRow d : ds) {
                if (want.compareTo(got) <= 0) {
                    break;
                }
                DeliveryItemRow item = s.deliveryItems.selectOne(new QueryWrapper<DeliveryItemRow>()
                        .eq("delivery_no", d.deliveryNo)
                        .eq("item_id", line.itemId()));
                if (item == null) {
                    continue;
                }
                found = true;
                BigDecimal take = FulfillmentStore.remaining(item).min(want.subtract(got));
                if (!FulfillmentStore.INTERCEPTABLE.contains(d.status) || take.signum() <= 0) {
                    continue;
                }
                s.deliveryItems.update(
                        null,
                        new UpdateWrapper<DeliveryItemRow>()
                                .setSql("intercepted_quantity = intercepted_quantity + {0}", take)
                                .eq("id", item.id));
                got = got.add(take);
                touched.computeIfAbsent(d.deliveryNo, k -> new LinkedHashSet<>())
                        .add(line.itemId());
            }
            boolean ok = got.compareTo(want) == 0;
            results.add(new InterceptLineResult(
                    line.itemId(),
                    line.quantity(),
                    new Quantity(got),
                    ok,
                    ok ? null : found ? "OUTBOUND" : "NOT_FOUND"));
        }
        return results;
    }

    private void saveIntercept(String aftersaleNo, String orderNo, InterceptResultView view) {
        InterceptRow row = new InterceptRow();
        row.aftersaleNo = aftersaleNo;
        row.orderNo = orderNo;
        row.result = FulfillmentStore.json(view);
        row.createdAt = s.nowLdt();
        intercepts.insert(row);
    }

    private void publishIntercept(String aftersaleNo, String orderNo, List<InterceptLineResult> results) {
        s.publish(new InterceptResult(
                DomainEvent.newEventId(),
                aftersaleNo,
                s.now(),
                orderNo,
                aftersaleNo,
                results.stream()
                        .map(r -> new InterceptLineOutcome(
                                r.itemId(), r.requested(), r.intercepted(), r.success(), r.reason()))
                        .toList(),
                s.bizCodeOf(orderNo)));
    }

    enum DropshipIntercept {
        /** 不是已交接的直发单，或供应链已同步作废采购单：按自营同一逻辑同步扣减。 */
        PROCEED,
        /** 已提交给供应商：结果经 PurchaseOrderCancelResolved 回报（{@link DeliveryControl#resolveSupplierCancel}）。 */
        PENDING,
        /** 已交接后的部分取消：供应商侧只能整单取消，这些行同步失败（OUTBOUND）。 */
        REJECTED
    }

    /**
     * 直发拦截（S6 步骤 3）：子单的发货单已交给供应链（supplier_po_no 不为空）且仍可拦截时，请求必须覆盖全部未发数量
     * （供应链按整张采购单取消，createForDelivery 按发货单幂等、不会给剩余行重建采购单），否则 REJECTED；
     * 覆盖时调 requestCancel：VOIDED（未提交即作废、或供应商侧已没有活单）/ NOT_FOUND 同步成功，PENDING 等供应链回报。
     * 冷静期内（未交接）返回 PROCEED，按现有逻辑同步拦截，之后交接任务不会再为它建采购单。
     */
    private DropshipIntercept dropshipIntercept(InterceptCommand cmd, List<DeliveryOrderRow> ds) {
        DeliveryOrderRow d = ds.stream()
                .filter(SupplierShipMode::handedOff)
                .filter(x -> FulfillmentStore.INTERCEPTABLE.contains(x.status))
                .findFirst()
                .orElse(null);
        if (d == null) {
            return DropshipIntercept.PROCEED;
        }
        Map<Long, BigDecimal> open = new LinkedHashMap<>();
        s.items(d.deliveryNo).forEach(i -> {
            BigDecimal r = FulfillmentStore.remaining(i);
            if (r.signum() > 0) {
                open.put(i.itemId, r);
            }
        });
        Map<Long, BigDecimal> requested = new LinkedHashMap<>();
        cmd.lines().forEach(l -> requested.merge(l.itemId(), l.quantity().value(), BigDecimal::add));
        boolean whole = !open.isEmpty()
                && open.entrySet().stream()
                        .allMatch(e -> requested
                                        .getOrDefault(e.getKey(), BigDecimal.ZERO)
                                        .compareTo(e.getValue())
                                >= 0);
        if (!whole) {
            dropship.count("cancel", "PARTIAL_REJECTED", d);
            log.info("dropship partial cancel after handoff rejected: delivery={} po={}", d.deliveryNo, d.supplierPoNo);
            return DropshipIntercept.REJECTED;
        }
        return switch (dropship.cancel(cmd.aftersaleNo(), d, open)) {
            case PENDING -> DropshipIntercept.PENDING;
            case VOIDED, NOT_FOUND -> DropshipIntercept.PROCEED;
        };
    }

    private static List<InterceptLineResult> failed(List<InterceptLine> lines, String reason) {
        return lines.stream()
                .map(l -> new InterceptLineResult(l.itemId(), l.quantity(), Quantity.of(0), false, reason))
                .toList();
    }

    /**
     * 店员确认了自提包裹在不在（cn-#144），或骑手撤回有了结果（cn-#170）：货还在门店就按申请的行扣减，售后随后退款；不在（已补记交货）按已出库回报，售后关闭、不退款。
     * 调用方已锁发货单；只处理仍待定的申请。
     */
    void resolveShelfCheck(String aftersaleNo, boolean onShelf) {
        InterceptRow row = intercepts.selectOne(
                new QueryWrapper<InterceptRow>().eq("aftersale_no", aftersaleNo).last("FOR UPDATE"));
        InterceptResultView prior =
                row == null ? null : FulfillmentStore.JSON.readValue(row.result, InterceptResultView.class);
        if (prior == null || !prior.pending()) {
            return;
        }
        List<InterceptLine> lines = prior.lines().stream()
                .map(l -> new InterceptLine(l.itemId(), l.requested()))
                .toList();
        Map<String, Set<Long>> touched = new LinkedHashMap<>();
        List<DeliveryOrderRow> ds = s.deliveriesOf(row.orderNo).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .map(d -> s.deliveryForUpdate(d.deliveryNo))
                .toList();
        List<InterceptLineResult> results = onShelf ? cut(lines, ds, touched) : failed(lines, "OUTBOUND");
        complete(row, results, touched);
    }

    /** 待定的拦截有了结果：整理发货单、改写记录、发 InterceptResult 并重算子单。 */
    private void complete(InterceptRow row, List<InterceptLineResult> results, Map<String, Set<Long>> touched) {
        List<String> voided = new ArrayList<>();
        for (String no : touched.keySet()) {
            voided.addAll(settler.settleAfterCut(s.delivery(no), DeliveryStatus.INTERCEPTED.name()));
        }
        intercepts.update(
                null,
                new UpdateWrapper<InterceptRow>()
                        .set("result", FulfillmentStore.json(new InterceptResultView(false, results, voided)))
                        .eq("aftersale_no", row.aftersaleNo));
        publishIntercept(row.aftersaleNo, row.orderNo, results);
        progress.recompute(row.orderNo);
    }

    private List<InterceptLineResult> rejectAll(List<InterceptLine> lines, List<DeliveryOrderRow> ds) {
        Set<Long> known = new java.util.HashSet<>();
        ds.forEach(d -> s.items(d.deliveryNo).forEach(i -> known.add(i.itemId)));
        return lines.stream()
                .map(l -> new InterceptLineResult(
                        l.itemId(),
                        l.quantity(),
                        Quantity.of(0),
                        false,
                        known.contains(l.itemId()) ? "OUTBOUND" : "NOT_FOUND"))
                .toList();
    }

    /**
     * 供应链回报直发取消结果（PurchaseOrderCancelResolved，消费者 fulfillment.supplierCancel）：成功的行按自营同一逻辑扣减并整理发货单，
     * 失败的行记 OUTBOUND；改写 delivery_intercept 的结果并发 InterceptResult（售后 InterceptFlow 据此退款或移出行），重算子单。
     * 只处理仍是 pending 的拦截请求（重复回报忽略）。
     */
    void resolveSupplierCancel(String requestNo, String deliveryNo, List<DeliveryControl.SupplierCancelLine> lines) {
        InterceptRow row = intercepts.selectOne(
                new QueryWrapper<InterceptRow>().eq("aftersale_no", requestNo).last("FOR UPDATE"));
        if (row == null) {
            log.info("supplier cancel result for unknown intercept ignored: request={}", requestNo);
            return;
        }
        InterceptResultView prior = FulfillmentStore.JSON.readValue(row.result, InterceptResultView.class);
        if (!prior.pending()) {
            return;
        }
        List<DeliveryOrderRow> ds = s.deliveriesOf(row.orderNo).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType))
                .map(d -> s.deliveryForUpdate(d.deliveryNo))
                .toList();
        List<InterceptLine> ok = lines.stream()
                .filter(DeliveryControl.SupplierCancelLine::success)
                .map(l -> new InterceptLine(l.itemId(), Quantity.of(l.quantity())))
                .toList();
        Map<String, Set<Long>> touched = new LinkedHashMap<>();
        List<InterceptLineResult> results = new ArrayList<>(cut(ok, ds, touched));
        lines.stream()
                .filter(l -> !l.success())
                .forEach(l -> results.add(new InterceptLineResult(
                        l.itemId(), Quantity.of(l.quantity()), Quantity.of(0), false, "OUTBOUND")));
        complete(row, results, touched);
        DeliveryOrderRow d = s.delivery(deliveryNo);
        dropship.count("cancel", results.stream().allMatch(InterceptLineResult::success) ? "SUCCEEDED" : "FAILED", d);
        log.info("dropship cancel resolved: delivery={} po={} request={}", deliveryNo, d.supplierPoNo, requestNo);
    }
}
