package com.yuanyuan.web.buyer.trade;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.BuyerServiceApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ScheduleCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderDetailView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家端服务工单（买家端 #22“预约服务”、订单详情服务行；迭代 6 切片 6A）：查看工单、可约时段、预约与改约。只返回本人的工单；改约 24 小时规则由履约判定，
 * 响应里的 bookable / reschedulable 与执行共用同一判定。
 */
@Tag(name = "buyer-service-orders")
@RestController
@RequestMapping("/api/buyer/v1/service-orders")
@BuyerOnly
class ServiceOrderController {

    private final BuyerServiceApi services;

    ServiceOrderController(BuyerServiceApi services) {
        this.services = services;
    }

    /** @param status PENDING_SCHEDULE / SCHEDULED / DISPATCHED / IN_PROGRESS / COMPLETED / FAILED / CANCELLED */
    record ServiceOrderResponse(
            String workOrderNo,
            String orderNo,
            String itemId,
            String serviceType,
            String title,
            String status,
            String scheduledDate,
            String windowCode,
            String windowStart,
            String windowEnd,
            String timeZone,
            String providerName,
            String technicianName,
            String failReason,
            String cancelReason,
            boolean onHold,
            boolean bookable,
            boolean reschedulable,
            String redoOf,
            Instant completedAt) {
        static ServiceOrderResponse of(WorkOrderView w) {
            return new ServiceOrderResponse(
                    w.workOrderNo(),
                    w.orderNo(),
                    String.valueOf(w.itemId()),
                    w.serviceType(),
                    w.title(),
                    w.status(),
                    w.scheduledDate() == null ? null : w.scheduledDate().toString(),
                    w.windowCode(),
                    w.windowStart() == null ? null : w.windowStart().toString(),
                    w.windowEnd() == null ? null : w.windowEnd().toString(),
                    w.timeZone(),
                    w.providerName(),
                    w.technicianName(),
                    w.failReason(),
                    w.cancelReason(),
                    w.onHold(),
                    w.bookable(),
                    w.reschedulable(),
                    w.redoOf(),
                    w.completedAt());
        }
    }

    record ServiceTimelineEntry(String action, String status, Instant at) {}

    /** @param url 文件的短时签名地址；没有文件的凭证（确认码等）为空 */
    record ServiceProofEntry(String proofType, String url, Instant at) {}

    record ServiceOrderDetailResponse(
            ServiceOrderResponse workOrder,
            String addressLine,
            String technicianMaskedPhone,
            int noShowCount,
            List<ServiceProofEntry> proofs,
            List<ServiceTimelineEntry> timeline) {
        @Override
        public String toString() {
            return "ServiceOrderDetailResponse[workOrder=" + workOrder + "]";
        }
    }

    record ServiceSlotResponse(
            String slotId,
            String date,
            String windowCode,
            String start,
            String end,
            String timeZone,
            boolean available) {
        static ServiceSlotResponse of(SlotView s) {
            return new ServiceSlotResponse(
                    String.valueOf(s.slotId()),
                    s.date().toString(),
                    s.windowCode(),
                    s.start().toString(),
                    s.end().toString(),
                    s.timeZone(),
                    s.available());
        }
    }

    record ServiceScheduleRequest(String slotId) {}

    @Operation(operationId = "buyerServiceOrderDetail", summary = "服务工单详情")
    @GetMapping("/{workOrderNo}")
    ServiceOrderDetailResponse detail(@PathVariable String workOrderNo, HttpServletRequest http) {
        WorkOrderDetailView d = services.get(Auth.buyer(http).accountId(), workOrderNo);
        return new ServiceOrderDetailResponse(
                ServiceOrderResponse.of(d.workOrder()),
                d.addressLine(),
                d.technicianMaskedPhone(),
                d.noShowCount(),
                d.proofs().stream()
                        .map(p -> new ServiceProofEntry(p.proofType(), p.url(), p.at()))
                        .toList(),
                d.timeline().stream()
                        .map(l -> new ServiceTimelineEntry(l.action(), l.toStatus(), l.at()))
                        .toList());
    }

    @Operation(operationId = "buyerServiceOrderSlots", summary = "可约时段")
    @GetMapping("/{workOrderNo}/slots")
    List<ServiceSlotResponse> slots(
            @PathVariable String workOrderNo,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(defaultValue = "21") int days,
            HttpServletRequest http) {
        return services.slots(Auth.buyer(http).accountId(), workOrderNo, from, days).stream()
                .map(ServiceSlotResponse::of)
                .toList();
    }

    @Operation(operationId = "buyerServiceOrderSchedule", summary = "预约或改约（Idempotency-Key 幂等）")
    @PostMapping("/{workOrderNo}/schedule")
    ServiceOrderResponse schedule(
            @PathVariable String workOrderNo,
            @RequestBody ServiceScheduleRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        long slotId;
        try {
            slotId = Long.parseLong(req.slotId());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.slotIdInvalid"));
        }
        return ServiceOrderResponse.of(
                services.schedule(Auth.buyer(http).accountId(), workOrderNo, new ScheduleCommand(slotId, key)));
    }
}
