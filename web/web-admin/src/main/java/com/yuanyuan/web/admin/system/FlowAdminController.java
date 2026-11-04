package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.trade.api.FlowQueryApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** “系统设置 / 交易流程查看”（管理后台 #23，变更 iteration-5 #252）：只读；参数在“参数与功能开关”调整。 */
@Tag(name = "admin-system-flows")
@RestController
@RequestMapping("/api/admin/v1/system/flows")
@RequirePermission(Permissions.SYSTEM_CONFIG)
class FlowAdminController {

    private final FlowQueryApi flows;

    FlowAdminController(FlowQueryApi flows) {
        this.flows = flows;
    }

    record FlowTimeoutItem(String action, String configKey, String currentValue) {}

    record FlowStageItem(
            String code,
            String mainStatus,
            String buyerLabel,
            String opsLabel,
            Map<String, List<String>> actions,
            List<String> nextStages,
            List<FlowTimeoutItem> timeouts,
            String orders) {}

    record FlowItem(
            String orderFlowType,
            String flowCode,
            int flowVersion,
            String name,
            boolean hasLogistics,
            String inFlightOrders,
            List<FlowStageItem> stages) {}

    @Operation(operationId = "systemListFlows", summary = "已加载的交易流程与在途子单数（只读）")
    @GetMapping
    List<FlowItem> list() {
        return flows.listFlows().stream()
                .map(f -> new FlowItem(
                        f.orderFlowType(),
                        f.flowCode(),
                        f.flowVersion(),
                        f.name(),
                        f.hasLogistics(),
                        String.valueOf(f.inFlightOrders()),
                        f.stages().stream()
                                .map(s -> new FlowStageItem(
                                        s.code(),
                                        s.mainStatus(),
                                        s.buyerLabel(),
                                        s.opsLabel(),
                                        s.actions(),
                                        s.nextStages(),
                                        s.timeouts().stream()
                                                .map(t -> new FlowTimeoutItem(
                                                        t.action(), t.configKey(), t.currentValue()))
                                                .toList(),
                                        String.valueOf(s.orders())))
                                .toList()))
                .toList();
    }
}
