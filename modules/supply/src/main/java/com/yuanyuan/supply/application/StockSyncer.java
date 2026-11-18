package com.yuanyuan.supply.application;

import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.StockManageApi.SupplierSyncResult;
import com.yuanyuan.inventory.api.StockManageApi.SyncSupplierStockCommand;
import com.yuanyuan.supply.infrastructure.CatalogRepository.BindingRow;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 把货源库存同步到绑定 offer 的供应商虚拟仓（总控决定 S1-1：同步调用 {@code StockManageApi.syncSupplierAvailable}，库存不订阅供应链事件）。
 *
 * <p>报告数 = ⌊货源各仓合计 ÷ pack_qty⌋，上限取绑定的 stock_cap；可售公式（安全水位、预占）在库存模块。每个绑定单独一个事务
 * （REQUIRES_NEW）：一个绑定的仓配置错误（如不是 SUPPLIER 仓）不影响其他绑定与收件消费，失败记日志并开工单；请求号 =
 * {@code sup-} + SHA-1(去重键:变体:offer) 的 40 位十六进制（≤ 64，重放时库存返回 DUPLICATE）。
 */
@Component
public class StockSyncer {

    private static final Logger log = LoggerFactory.getLogger(StockSyncer.class);

    private final StockManageApi stockManage;
    private final SupplyExceptions exceptions;
    private final TransactionTemplate requiresNew;

    public StockSyncer(StockManageApi stockManage, SupplyExceptions exceptions, PlatformTransactionManager txm) {
        this.stockManage = stockManage;
        this.exceptions = exceptions;
        this.requiresNew = new TransactionTemplate(txm);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** @return 成功同步的绑定数 */
    public int sync(List<BindingRow> bindings, long totalAvailable, Instant observedAt, String sourceKey) {
        int ok = 0;
        for (BindingRow b : bindings) {
            long reported = Math.max(0, totalAvailable) / Math.max(1, b.packQty());
            String requestId = requestId(sourceKey, b.sourceVariantId(), b.offerId());
            try {
                SupplierSyncResult r =
                        requiresNew.execute(s -> stockManage.syncSupplierAvailable(new SyncSupplierStockCommand(
                                SupplySettings.SELF_SELLER_ID,
                                b.warehouseId(),
                                b.offerId(),
                                b.productId(),
                                BigDecimal.valueOf(reported),
                                b.stockCap(),
                                observedAt,
                                requestId)));
                log.debug(
                        "supplier stock synced: offer={} warehouse={} reported={} -> {}",
                        b.offerId(),
                        b.warehouseId(),
                        reported,
                        r);
                ok++;
            } catch (RuntimeException e) {
                log.warn(
                        "supplier stock sync failed: offer={} warehouse={} binding={}",
                        b.offerId(),
                        b.warehouseId(),
                        b.id(),
                        e);
                exceptions.open(
                        b.supplierId(),
                        "STOCK_SYNC_FAILED",
                        "BINDING",
                        String.valueOf(b.id()),
                        e.getClass().getSimpleName(),
                        "sync to warehouse " + b.warehouseId() + " failed");
            }
        }
        return ok;
    }

    static String requestId(String sourceKey, long variantId, long offerId) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-1")
                    .digest((sourceKey + ":" + variantId + ":" + offerId).getBytes(StandardCharsets.UTF_8));
            return "sup-" + HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
