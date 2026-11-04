package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.trade.api.FlowQueryApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.domain.BuiltinFlow;
import com.yuanyuan.trade.infrastructure.FlowStatsMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/** {@link FlowQueryApi} 实现（变更 iteration-5 #252）：只读内置流程定义，不提供编辑（流程变更走代码评审与发布）。 */
@Service
class FlowQueryService implements FlowQueryApi {

    private record FlowDef(String type, String name, FulfillmentType fulfillment, DeliveryBy deliveryBy) {}

    private static final List<FlowDef> FLOWS = List.of(
            new FlowDef("PHYSICAL_PLATFORM", "实物 · 平台配送", FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM),
            new FlowDef("PHYSICAL_SELLER", "实物 · 商家配送", FulfillmentType.PHYSICAL, DeliveryBy.SELLER),
            new FlowDef("PHYSICAL_WITH_INSTALL", "实物 · 送装", FulfillmentType.PHYSICAL, DeliveryBy.PLATFORM),
            new FlowDef("VOUCHER", "服务券", FulfillmentType.VOUCHER, null),
            new FlowDef("CREDENTIAL", "数字凭证", FulfillmentType.CREDENTIAL, null));

    private final FlowStatsMapper stats;
    private final SysConfig config;

    FlowQueryService(FlowStatsMapper stats, SysConfig config) {
        this.stats = stats;
        this.config = config;
    }

    @Override
    public List<FlowView> listFlows() {
        Map<String, Map<String, Long>> counts = new HashMap<>();
        for (FlowStatsMapper.FlowCount c : stats.countInFlight()) {
            counts.computeIfAbsent(c.orderFlowType, k -> new HashMap<>()).put(c.status, c.orders);
        }
        return FLOWS.stream()
                .map(f -> view(f, counts.getOrDefault(f.type(), Map.of())))
                .toList();
    }

    private FlowView view(FlowDef f, Map<String, Long> counts) {
        List<StageView> stages = new ArrayList<>();
        long inFlight = 0;
        for (OrderStatus s : OrderStatus.values()) {
            long n = counts.getOrDefault(s.name(), 0L);
            inFlight += n;
            stages.add(new StageView(
                    BuiltinFlow.stageOf(s),
                    s.name(),
                    BuiltinFlow.buyerStatusText(s, f.fulfillment()),
                    BuiltinFlow.opsStatusText(s),
                    actions(s, f.fulfillment()),
                    BuiltinFlow.nextStages(s).stream().map(OrderStatus::name).toList(),
                    BuiltinFlow.timeouts(s, f.fulfillment()).stream()
                            .map(t -> new TimeoutView(
                                    t.action(), t.configKey(), config.getString(t.configKey(), t.defaultValue())))
                            .toList(),
                    n));
        }
        return new FlowView(
                f.type(),
                BuiltinFlow.FLOW_CODE,
                BuiltinFlow.FLOW_VERSION,
                f.name(),
                f.fulfillment() == FulfillmentType.PHYSICAL,
                inFlight,
                stages);
    }

    private static Map<String, List<String>> actions(OrderStatus status, FulfillmentType fulfillment) {
        Map<String, List<String>> out = new TreeMap<>();
        for (Map.Entry<Viewer, java.util.Set<String>> e :
                BuiltinFlow.stageActions(status, fulfillment).entrySet()) {
            out.put(e.getKey().name(), e.getValue().stream().sorted().toList());
        }
        return out;
    }
}
