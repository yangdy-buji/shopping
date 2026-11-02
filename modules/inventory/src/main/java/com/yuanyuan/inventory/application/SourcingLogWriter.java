package com.yuanyuan.inventory.application;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.inventory.api.StockApi.ShortageLine;
import com.yuanyuan.inventory.domain.AllocationStatus;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationRow;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 选仓日志（sourcing_log）：写入真实选仓（sourceAndLock、补发、改派）的候选、排除原因、规则轨迹与结果，预演不记；
 * 并从最近一次结果还原 sourceAndLock 的幂等重放（库存“选仓（订单寻源）”，变更 iteration-2 #42）。不开事务，随调用方事务写入。
 */
@Component
class SourcingLogWriter {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private final SourcingMapper sourcing;
    private final InventoryMiscMapper misc;
    private final IdGenerator ids;

    SourcingLogWriter(SourcingMapper sourcing, InventoryMiscMapper misc, IdGenerator ids) {
        this.sourcing = sourcing;
        this.misc = misc;
        this.ids = ids;
    }

    /** 重放还原的结果事实；没有日志时 split 用分配推导的默认值。 */
    record Replay(boolean lowStock, boolean split, List<ShortageLine> giftShortages) {}

    Replay replay(String parentOrderNo, boolean defaultSplit) {
        String stored = misc.lastSourcingResult(parentOrderNo);
        if (stored == null) {
            return new Replay(false, defaultSplit, List.of());
        }
        JsonNode n = JSON.readTree(stored);
        List<ShortageLine> gifts = new ArrayList<>();
        for (JsonNode g : n.path("giftShortages")) {
            gifts.add(new ShortageLine(
                    Long.parseLong(g.path("itemId").asString()),
                    g.path("itemType").asString(),
                    Long.parseLong(g.path("offerId").asString()),
                    Quantity.of(g.path("requested").asString()),
                    new BigDecimal(g.path("allocatable").asString())));
        }
        return new Replay(n.path("lowStock").asBoolean(false), n.path("split").asBoolean(defaultSplit), gifts);
    }

    /** 选仓结果 JSON（sourcing_log.result；sourceAndLock 重放据此还原 lowStock / split / giftShortages）。 */
    static ObjectNode resultJson(
            String type,
            List<OrderAllocationRow> created,
            List<ShortageLine> gifts,
            boolean lowStock,
            boolean split,
            boolean fallbackUsed) {
        ObjectNode result = JSON.createObjectNode();
        result.put("type", type);
        ArrayNode allocs = result.putArray("allocations");
        for (OrderAllocationRow a : created) {
            allocs.addObject()
                    .put("orderNo", a.orderNo)
                    .put("itemId", String.valueOf(a.itemId))
                    .put("itemType", a.itemType)
                    .put("offerId", String.valueOf(a.offerId))
                    .put("warehouseId", String.valueOf(a.warehouseId))
                    .put("quantity", SourcingEngine.plain(a.quantity));
        }
        ArrayNode giftArr = result.putArray("giftShortages");
        for (ShortageLine g : gifts) {
            giftArr.addObject()
                    .put("itemId", String.valueOf(g.itemId()))
                    .put("itemType", g.itemType())
                    .put("offerId", String.valueOf(g.offerId()))
                    .put("requested", g.requested().toString())
                    .put("allocatable", SourcingEngine.plain(g.allocatable()));
        }
        result.put("lowStock", lowStock);
        result.put("split", split);
        result.put("fallbackUsed", fallbackUsed);
        return result;
    }

    /** 选仓日志：只记真实选仓（sourceAndLock、补发、改派），预演不记。 */
    void write(
            String bizNo,
            long sellerId,
            String zip,
            SourcingEngine.Outcome out,
            RuleChainSourcing.Plan plan,
            ObjectNode result,
            LocalDateTime now) {
        ArrayNode trace = JSON.createArrayNode();
        if (plan != null) {
            for (RuleChainSourcing.Decision d : plan.trace()) {
                ObjectNode t = trace.addObject().put("ruleCode", d.ruleCode()).put("reason", d.reason());
                ArrayNode kept = t.putArray("keptWarehouseIds");
                d.keptWarehouseIds().forEach(id -> kept.add(String.valueOf(id)));
            }
        }
        String state = out == null || out.shipToState() == null ? "" : out.shipToState();
        sourcing.insertLog(
                ids.nextId(),
                bizNo,
                sellerId,
                zip == null ? "" : truncate(zip, 10),
                truncate(state, 2),
                JSON.writeValueAsString(out == null ? List.of() : out.candidates()),
                JSON.writeValueAsString(out == null ? List.of() : out.excluded()),
                trace.toString(),
                result.toString(),
                result.path("split").asBoolean(false),
                result.path("fallbackUsed").asBoolean(false),
                now);
    }

    /** 人工改派的选仓日志：规则轨迹为 MANUAL_REALLOCATE，保留到哪个仓与数量。 */
    void writeReallocation(
            String requestId,
            OrderAllocationRow source,
            long toWarehouseId,
            BigDecimal qty,
            AllocationStatus status,
            String reason,
            LocalDateTime now) {
        ObjectNode result = JSON.createObjectNode();
        result.put("type", "REALLOCATE");
        result.put("orderNo", source.orderNo);
        result.put("itemId", String.valueOf(source.itemId));
        result.put("offerId", String.valueOf(source.offerId));
        result.put("fromWarehouseId", String.valueOf(source.warehouseId));
        result.put("toWarehouseId", String.valueOf(toWarehouseId));
        result.put("quantity", SourcingEngine.plain(qty));
        result.put("status", status.name());
        result.put("split", false);
        result.put("fallbackUsed", false);
        ArrayNode trace = JSON.createArrayNode();
        trace.addObject()
                .put("ruleCode", "MANUAL_REALLOCATE")
                .put("reason", reason == null ? "operator reallocation" : reason)
                .putArray("keptWarehouseIds")
                .add(String.valueOf(toWarehouseId));
        sourcing.insertLog(
                ids.nextId(),
                requestId,
                source.sellerId,
                "",
                "",
                "[]",
                "[]",
                trace.toString(),
                result.toString(),
                false,
                false,
                now);
    }

    static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
