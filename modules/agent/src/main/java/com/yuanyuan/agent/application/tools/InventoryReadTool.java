package com.yuanyuan.agent.application.tools;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.ReadTool;
import com.yuanyuan.common.BizException;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.spi.BizContext;
import java.util.List;
import org.springframework.stereotype.Component;

/** {@code inventory.get}：经 inventory {@link StockQueryApi#batchGetStock}（各仓可售、预占、安全水位、是否有货；平台 SPI 计划 N3 步骤 2），每次最多 50 个 offer。 */
@Component
class InventoryReadTool implements ReadTool<InventoryReadTool.Query, InventoryReadTool.Output> {

    static final int MAX_OFFERS = 50;

    private final StockQueryApi stock;

    InventoryReadTool(StockQueryApi stock) {
        this.stock = stock;
    }

    record Query(List<Long> offerIds) {}

    record Warehouse(long warehouseId, String warehouseCode, String available, String locked, String safetyStock) {}

    record Offer(
            long offerId,
            long productId,
            String totalAvailable,
            String totalLocked,
            boolean inStock,
            List<Warehouse> byWarehouse) {}

    record Output(List<Offer> offers) {}

    @Override
    public String name() {
        return "inventory.get";
    }

    @Override
    public String description() {
        return "Get stock for up to 50 offers: available and reserved units per warehouse, safety stock, in stock or not.";
    }

    @Override
    public String inputSchema() {
        return """
                {"type":"object","properties":{"offerIds":{"type":"array","items":{"type":"integer"},"minItems":1,"maxItems":50}},\
                "required":["offerIds"],"additionalProperties":false}""";
    }

    @Override
    public Class<Query> queryType() {
        return Query.class;
    }

    @Override
    public Output run(Query q, BizContext biz) {
        if (q.offerIds() == null || q.offerIds().isEmpty() || q.offerIds().size() > MAX_OFFERS) {
            throw new BizException(AgentError.AGT_TOOL_INVALID_INPUT);
        }
        return new Output(stock.batchGetStock(q.offerIds().stream().distinct().toList()).stream()
                .map(o -> new Offer(
                        o.offerId(),
                        o.productId(),
                        ToolViews.decimal(o.totalAvailable()),
                        ToolViews.decimal(o.totalLocked()),
                        o.inStock(),
                        o.byWarehouse() == null
                                ? List.of()
                                : o.byWarehouse().stream()
                                        .map(w -> new Warehouse(
                                                w.warehouseId(),
                                                w.warehouseCode(),
                                                ToolViews.decimal(w.available()),
                                                ToolViews.decimal(w.locked()),
                                                ToolViews.decimal(w.safetyStock())))
                                        .toList()))
                .toList());
    }
}
