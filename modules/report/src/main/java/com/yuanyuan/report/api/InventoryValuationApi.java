package com.yuanyuan.report.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 期初库存估值补记的试算（UAT E20，变更 iteration-5 #726）：只读，按数据算出切片 D2 上线前没有凭证的在库价值，并与当前账实差额比对。
 * 口径见 {@code report.domain.OpeningValuation}。全新库返回 computed = 0、applicable = false。
 * 调用方：web-admin（inventory:opening-balance）——试算展示；applicable 时把 remaining 交给结算 InventoryOpeningApi 补记。
 */
public interface InventoryValuationApi {

    OpeningValuationView openingBackfill();

    /**
     * @param kind stock_log.biz_type（ADJUST、STOCKTAKE、SHIP、RESTORE 等）；不带成本、按当前均价计价的追加 _UNCOSTED
     * @param rows 流水条数
     * @param quantity 在库数量变动（字符串，3 位小数）
     */
    record OpeningComponent(String kind, long rows, String quantity, Money amount) {}

    /**
     * @param ledgerStart 账本开始记库存凭证的时间（最早一张 INVENTORY / COGS 凭证，不含补记）；没有凭证为空
     * @param computed 按数据算出的期初价值
     * @param alreadyPosted 已补记金额
     * @param remaining computed − alreadyPosted（待补记）
     * @param currentGap 当前估值 − INVENTORY_ASSET 账面
     * @param tolerance 账实核对容差（与每日对账同一公式）
     * @param consistent remaining 与 currentGap 在容差内一致
     * @param applicable remaining ≠ 0 且 consistent：可以补记
     */
    record OpeningValuationView(
            Instant ledgerStart,
            List<OpeningComponent> components,
            Money computed,
            Money alreadyPosted,
            Money remaining,
            Money currentGap,
            Money tolerance,
            boolean consistent,
            boolean applicable) {}
}
