package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.supply.InventoryPort;
import com.yuanyuan.spi.supply.StockLevel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * 库存（{@code product/stock/queryByVid}，每个变体 10 积分）：只取 {@code cjInventoryNum}（CJ 实库），忽略工厂虚库；只要发货国（连接参数
 * {@code ship-from}，缺省 US）的仓，按 areaEn / 国家拆成 {@link StockLevel}。
 */
final class CjInventoryPort implements InventoryPort {

    private final CjHttp http;

    CjInventoryPort(CjHttp http) {
        this.http = http;
    }

    @Override
    public List<StockLevel> queryStock(CallContext ctx, List<String> sourceVariantIds) {
        CjHttp.Session s = http.session(ctx);
        String from = PluginSettings.nonBlank(ctx, "ship-from").orElse("US");
        Instant now = Instant.now(ctx.clock());
        List<StockLevel> out = new ArrayList<>();
        for (String vid : sourceVariantIds) {
            CjHttp.CjResponse r =
                    s.get("stockQueryByVid", "product/stock/queryByVid", CjHttp.query("vid", vid), 10, false);
            JsonNode d = s.require(r, "stockQueryByVid", false);
            for (JsonNode w : CjCodec.list(d)) {
                String country = CjCodec.text(w, "countryCode", "");
                if (!country.isEmpty() && !country.equalsIgnoreCase(from)) {
                    continue;
                }
                long qty = CjCodec.longValue(w, "cjInventoryNum", CjCodec.longValue(w, "storageNum", 0));
                out.add(new StockLevel(vid, CjCodec.text(w, "areaEn", country), Math.max(0, qty), now));
            }
        }
        return out;
    }
}
