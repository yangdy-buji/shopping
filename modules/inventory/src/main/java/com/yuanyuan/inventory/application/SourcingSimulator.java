package com.yuanyuan.inventory.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.RuleDecisionView;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SimulateCommand;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SimulationResult;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SourcingLogQuery;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SourcingLogView;
import com.yuanyuan.inventory.domain.LineItemType;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 选仓规则模拟与选仓日志查询（管理后台“选仓规则”，库存“选仓（订单寻源）”模拟；变更 iteration-2 #45）：
 * 单笔模拟走与预演相同的规则链；批量模拟用过去 N 天的订单选仓日志（收货邮编与主商品）按当前库存重放，统计拆单率与平均分区。
 * 只读，不开事务（由 {@link WarehouseAdminService} 的只读事务承载）。
 *
 * <p>用途：运营调整规则链顺序或参数前，先用 rulesOverride 试算“新规则下拆单率、平均分区会怎样”，再保存。
 * 历史重放的近似：同一订单同 offer 的多行合并为一行、赠品不参与，库存取当前数量（不是下单当时），所以只作趋势参考。
 */
@Component
class SourcingSimulator {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** 批量模拟最多重放的历史订单数。 */
    static final int HISTORY_SAMPLE_LIMIT = 500;

    private final SourcingMapper sourcing;
    private final StockOrderService orders;
    private final Clock clock;

    SourcingSimulator(SourcingMapper sourcing, StockOrderService orders, Clock clock) {
        this.sourcing = sourcing;
        this.orders = orders;
        this.clock = clock;
    }

    SimulationResult simulate(SimulateCommand cmd) {
        List<RuleChainSourcing.RuleConfig> rules =
                cmd.rulesOverride() == null || cmd.rulesOverride().isEmpty()
                        ? null
                        : WarehouseAdminService.parseRules(cmd.rulesOverride());
        if (cmd.historyDays() != null) {
            return simulateHistory(cmd.sellerId(), cmd.historyDays(), rules);
        }
        if (cmd.shipToZip() == null
                || !WarehouseAdminService.ZIP.matcher(cmd.shipToZip().trim()).matches()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.simulationRequired"));
        }
        cmd.lines().forEach(l -> StockOrderService.requireWholePositive(l.quantity()));
        SourcingEngine.Outcome out =
                orders.preview(cmd.sellerId(), cmd.shipToZip().trim(), cmd.lines(), rules);
        StockApi.PreviewSourcingResult preview = orders.previewResult(cmd.lines(), out);
        List<RuleDecisionView> trace = out.plan().trace().stream()
                .map(d -> new RuleDecisionView(d.ruleCode(), d.keptWarehouseIds(), d.reason()))
                .toList();
        return new SimulationResult(trace, preview.allocations(), null, null, 1);
    }

    private SimulationResult simulateHistory(long sellerId, int days, List<RuleChainSourcing.RuleConfig> rules) {
        if (days < 1 || days > 90) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.historyDays"));
        }
        LocalDateTime to = now();
        LocalDateTime from = to.minusDays(days);
        int sample = 0;
        int splits = 0;
        BigDecimal zoneSum = BigDecimal.ZERO;
        int packages = 0;
        for (SourcingMapper.LogRow log : sourcing.logs(sellerId, null, from, to, HISTORY_SAMPLE_LIMIT, 0)) {
            JsonNode result = JSON.readTree(log.result);
            if (!"ORDER".equals(result.path("type").asString("ORDER"))) {
                continue; // 只重放订单选仓，不含补发与改派
            }
            Map<Long, BigDecimal> qtyByOffer = new LinkedHashMap<>();
            for (JsonNode a : result.path("allocations")) {
                if (LineItemType.GIFT.is(a.path("itemType").asString(LineItemType.GOODS.name()))) {
                    continue;
                }
                qtyByOffer.merge(
                        Long.parseLong(a.path("offerId").asString()),
                        new BigDecimal(a.path("quantity").asString()),
                        BigDecimal::add);
            }
            if (qtyByOffer.isEmpty() || log.shipToZip == null || log.shipToZip.isBlank()) {
                continue;
            }
            List<StockApi.PreviewLine> lines = new ArrayList<>();
            qtyByOffer.forEach((o, q) -> lines.add(new StockApi.PreviewLine(o, new Quantity(q), null)));
            SourcingEngine.Outcome out = orders.preview(sellerId, log.shipToZip, lines, rules);
            sample++;
            if (out.plan().split()) {
                splits++;
            }
            for (Long wh : out.plan().warehouseIds()) {
                zoneSum = zoneSum.add(BigDecimal.valueOf(out.zones().getOrDefault(wh, 9)));
                packages++;
            }
        }
        BigDecimal splitRate = sample == 0
                ? BigDecimal.ZERO
                : BigDecimal.valueOf(splits).divide(BigDecimal.valueOf(sample), 4, RoundingMode.HALF_UP);
        BigDecimal avgZone =
                packages == 0 ? BigDecimal.ZERO : zoneSum.divide(BigDecimal.valueOf(packages), 2, RoundingMode.HALF_UP);
        return new SimulationResult(List.of(), List.of(), splitRate, avgZone, sample);
    }

    PageResult<SourcingLogView> sourcingLogs(SourcingLogQuery q) {
        PageQuery page = q.page() == null ? new PageQuery(1, 20) : q.page();
        String bizNo =
                q.bizNo() == null || q.bizNo().isBlank() ? null : q.bizNo().trim();
        LocalDateTime from = utc(q.from());
        LocalDateTime to = utc(q.to());
        long total = sourcing.countLogs(q.sellerId(), bizNo, from, to);
        List<SourcingLogView> items = sourcing.logs(q.sellerId(), bizNo, from, to, page.size(), page.offset()).stream()
                .map(SourcingSimulator::logView)
                .toList();
        return PageResult.of(items, total, page);
    }

    static SourcingLogView logView(SourcingMapper.LogRow r) {
        List<RuleDecisionView> trace = new ArrayList<>();
        for (JsonNode t : JSON.readTree(r.ruleTrace == null ? "[]" : r.ruleTrace)) {
            List<Long> kept = new ArrayList<>();
            for (JsonNode k : t.path("keptWarehouseIds")) {
                kept.add(Long.parseLong(k.asString()));
            }
            trace.add(new RuleDecisionView(
                    t.path("ruleCode").asString(), kept, t.path("reason").asString(null)));
        }
        return new SourcingLogView(
                r.bizNo,
                r.shipToZip,
                listOfMaps(r.candidates),
                listOfMaps(r.excluded),
                trace,
                r.result == null ? Map.of() : JSON.readValue(r.result, new TypeReference<Map<String, Object>>() {}),
                Boolean.TRUE.equals(r.split),
                Boolean.TRUE.equals(r.fallbackUsed),
                r.createdAt == null ? null : r.createdAt.toInstant(ZoneOffset.UTC));
    }

    private static List<Map<String, Object>> listOfMaps(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return JSON.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
    }

    private static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
