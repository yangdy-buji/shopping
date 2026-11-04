package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.SystemTrigger;
import com.yuanyuan.aftersale.application.AftersaleFlow.CreateSpec;
import com.yuanyuan.aftersale.application.AftersaleFlow.LineSpec;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.pricing.core.ItemType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 服务行售后（售后“增值服务”；迭代 6 切片 6A）：买家取消未履约服务（仅退款（未发货），自动同意，拦截即取消工单）、
 * 已完成服务的质量问题（仅退款（已发货），不经退货政策引擎，待审核，可同意退款或 redoService）、系统联动单（主商品退款、工单失败、60 天未预约）。
 */
@Component
class ServiceAftersale {

    static final String NOT_NEEDED = "SERVICE_NOT_NEEDED";
    static final String QUALITY = "INSTALL_QUALITY";
    /** 系统原因：服务未能履约（工单失败、超期取消、联动退款；迁移 V202612224404 预置，买家不可选）。 */
    static final String UNFULFILLED = "SERVICE_UNFULFILLED";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AftersaleFlow flow;
    private final ServiceWorkOrders workOrders;
    private final SysConfig config;
    private final AftersaleSupport s;

    ServiceAftersale(AftersaleFlow flow, ServiceWorkOrders workOrders, SysConfig config, AftersaleSupport s) {
        this.flow = flow;
        this.workOrders = workOrders;
        this.config = config;
        this.s = s;
    }

    static boolean isService(OrderContext ctx, List<ItemApply> items) {
        return items != null
                && !items.isEmpty()
                && items.stream().anyMatch(i -> ctx.item(i.itemId()).itemType() == ItemType.SERVICE);
    }

    private static BizException notEligible(String variant) {
        return new BizException(
                AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, variant));
    }

    /** 买家（或客服代客）申请：全部行须是服务行，一张售后单一种处理。 */
    Agg apply(
            OrderContext ctx,
            AftersaleType type,
            ReasonDef reason,
            List<ItemApply> items,
            String description,
            List<String> evidence,
            Initiator initiator,
            Actor actor,
            String caseNo) {
        List<LineSpec> lines = new ArrayList<>();
        boolean quality = type == AftersaleType.REFUND_ONLY_SHIPPED;
        for (ItemApply i : items) {
            if (ctx.item(i.itemId()).itemType() != ItemType.SERVICE) {
                throw notEligible("service.mixedLines");
            }
            WorkOrderView w = workOrders.latest(ctx.order().orderNo(), i.itemId());
            if (w == null) {
                throw notEligible("service.noWorkOrder");
            }
            WorkOrderStatus st = WorkOrderStatus.valueOf(w.status());
            if (quality) {
                if (st != WorkOrderStatus.COMPLETED) {
                    throw notEligible("service.notCompleted");
                }
                Instant done = w.completedAt();
                Duration window = config.getDuration("aftersale.service-quality-window", Duration.ofDays(90));
                if (done != null && done.plus(window).isBefore(s.now())) {
                    throw notEligible("service.qualityWindowClosed");
                }
            } else if (type != AftersaleType.REFUND_ONLY_UNSHIPPED) {
                throw notEligible("service.typeInvalid");
            } else if (!st.cancellable()) {
                throw notEligible("service.alreadyStarted");
            }
            lines.add(new LineSpec(i.itemId(), ctx.line(i.itemId()).remainingQty(), null));
        }
        return flow.create(new CreateSpec(
                ctx,
                type,
                initiator,
                null,
                reason,
                description,
                evidence,
                lines,
                List.of(),
                false,
                !quality,
                actor,
                caseNo,
                null));
    }

    /**
     * 系统联动单（initiator = SYSTEM）。未履约（工单未开工或已失败 / 已取消）走仅退款（未发货）并“拦截”；已完工走仅退款（已发货）政策内。
     *
     * @param completed 工单已完工（主商品商家责任退货时一并退）
     * @param linkedTo 主售后单号，可空
     */
    Agg system(
            OrderContext ctx,
            long itemId,
            Quantity quantity,
            boolean completed,
            SystemTrigger trigger,
            ReasonDef reason,
            String linkedTo) {
        Agg a = flow.create(new CreateSpec(
                ctx,
                completed ? AftersaleType.REFUND_ONLY_SHIPPED : AftersaleType.REFUND_ONLY_UNSHIPPED,
                Initiator.SYSTEM,
                trigger,
                reason,
                null,
                List.of(),
                List.of(new LineSpec(itemId, quantity, null)),
                List.of(),
                false,
                true,
                Actor.SYSTEM,
                null,
                null));
        if (linkedTo != null) {
            flow.store.lines.setLinked(a.no(), linkedTo);
            a.o.linkedAftersaleNo = linkedTo;
        }
        return a;
    }

    /** 下单快照 after_sale_policy.completedServiceRefund。 */
    static String completedRule(String afterSalePolicyJson) {
        if (afterSalePolicyJson == null || afterSalePolicyJson.isBlank()) {
            return null;
        }
        JsonNode n = JSON.readTree(afterSalePolicyJson);
        return n.hasNonNull("completedServiceRefund")
                ? n.get("completedServiceRefund").asString()
                : null;
    }
}
