package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.ProductTradeAdminApi.ImportedTrade;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetProduct;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository.TradeRow;
import com.yuanyuan.common.BizException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 规格表导入的底价部分：写入、内容哈希与“后台改过不覆盖”。 */
@Component
class SpecSheetTrades {

    static final String TRADE = "TRADE";

    private final ImportItemRepository items;
    private final ProductTradeRepository trades;
    private final ProductTradeService tradeService;
    private final TransactionTemplate tx;
    private final ImportRecords records;

    SpecSheetTrades(
            ImportItemRepository items,
            ProductTradeRepository trades,
            ProductTradeService tradeService,
            PlatformTransactionManager txManager,
            ImportRecords records) {
        this.items = items;
        this.trades = trades;
        this.tradeService = tradeService;
        this.tx = new TransactionTemplate(txManager);
        this.records = records;
    }

    /** 已有产品的底价：与上次导入写入的相同才更新，后台改过的不覆盖。 */
    void existingTrades(SpecSheetRun run, String ref, List<SheetProduct> products, Map<String, Long> ids) {
        for (SheetProduct p : products) {
            Long productId = ids.get(p.key().strip());
            if (productId == null) {
                // 预演里待新建的产品，已计入新建
                continue;
            }
            String key = p.key().strip();
            try {
                TradeRow row =
                        trades.find(List.of(productId)).stream().findFirst().orElse(null);
                String fresh = tradeHash(trade(p));
                String current = row == null ? null : tradeHash(row);
                String recorded = items.hash(TRADE, key).orElse(null);
                if (fresh.equals(current)) {
                    run.tradeUnchanged++;
                    records.recordIfDifferent(run, TRADE, key, recorded, fresh);
                } else if (current != null && !current.equals(recorded) && !run.overwrite) {
                    run.todo(ref, "trade", "MANUAL_TRADE", key);
                } else {
                    run.tradeUpdated++;
                    if (!run.dry) {
                        tx.executeWithoutResult(st -> writeTrade(run, productId, p));
                    }
                }
            } catch (BizException e) {
                run.todo(ref, "trade", "FAILED", e.code());
            }
        }
    }

    void writeTrade(SpecSheetRun run, long productId, SheetProduct p) {
        ImportedTrade t = trade(p);
        tradeService.importTrade(productId, t, run.op);
        items.upsert(TRADE, p.key().strip(), tradeHash(t), null, records.now());
    }

    /** 底价的来源键一律是产品的 key（入参里的 sourceKey 不读）。 */
    private static ImportedTrade trade(SheetProduct p) {
        ImportedTrade t = p.trade();
        return new ImportedTrade(
                p.key().strip(), t.floorPrice(), t.currency(), t.incoterm(), t.moqQty(), t.sourceRef(), t.raw());
    }

    private record TradeFingerprint(
            String floor, String currency, String incoterm, Integer moq, String sourceRef, Map<String, String> raw) {}

    static String tradeHash(ImportedTrade t) {
        return tradeHash(t.floorPrice(), t.currency(), t.incoterm(), t.moqQty(), t.sourceRef(), t.raw());
    }

    static String tradeHash(TradeRow r) {
        Map<String, String> raw = null;
        if (r.rawJson() != null) {
            raw = new TreeMap<>();
            Map<?, ?> m = B2bJson.JSON.readValue(r.rawJson(), Map.class);
            for (Map.Entry<?, ?> e : m.entrySet()) {
                raw.put(String.valueOf(e.getKey()), e.getValue() == null ? null : String.valueOf(e.getValue()));
            }
        }
        return tradeHash(r.floorPrice(), r.currency(), r.incoterm(), r.moqQty(), r.sourceRef(), raw);
    }

    private static String tradeHash(
            BigDecimal floor,
            String currency,
            String incoterm,
            Integer moq,
            String sourceRef,
            Map<String, String> raw) {
        return ImportHashes.sha256(B2bJson.JSON.writeValueAsString(new TradeFingerprint(
                floor == null
                        ? null
                        : (floor.scale() <= 2 ? floor.setScale(2, RoundingMode.UNNECESSARY) : floor).toPlainString(),
                upper(currency),
                upper(incoterm),
                moq,
                ImportTexts.blank(sourceRef) ? null : sourceRef,
                raw == null || raw.isEmpty() ? null : new TreeMap<>(raw))));
    }

    private static String upper(String s) {
        return ImportTexts.blank(s) ? null : s.strip().toUpperCase(Locale.ROOT);
    }
}
