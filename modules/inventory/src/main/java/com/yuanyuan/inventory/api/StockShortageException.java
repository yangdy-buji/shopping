package com.yuanyuan.inventory.api;

import com.yuanyuan.common.BizException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 库存不足（主商品行）：携带缺货行，交易用于提示买家。只缺赠品不抛本异常，见 {@link StockApi.SourceAndLockResult#onlyGiftShort()}。
 * details.lines 中 id 与数量都是字符串（API 规范 §2）。
 */
public class StockShortageException extends BizException {

    private final transient List<StockApi.ShortageLine> lines;

    public StockShortageException(List<StockApi.ShortageLine> lines) {
        super(
                InventoryError.INV_STOCK_NOT_ENOUGH,
                InventoryError.INV_STOCK_NOT_ENOUGH.defaultMessage(),
                Map.of(
                        "lines",
                        lines.stream().map(StockShortageException::detail).toList()));
        this.lines = List.copyOf(lines);
    }

    public List<StockApi.ShortageLine> lines() {
        return lines;
    }

    private static Map<String, Object> detail(StockApi.ShortageLine l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("itemId", String.valueOf(l.itemId()));
        m.put("itemType", l.itemType());
        m.put("offerId", String.valueOf(l.offerId()));
        m.put("requested", l.requested().toString());
        m.put("allocatable", l.allocatable().stripTrailingZeros().toPlainString());
        return m;
    }
}
