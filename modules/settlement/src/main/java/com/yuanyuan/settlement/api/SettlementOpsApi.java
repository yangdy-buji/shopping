package com.yuanyuan.settlement.api;

import java.time.Instant;

/**
 * 结算运维写接口（平台 SPI S7，platform-spi #901）。调用方：web-admin（审计由调用方记）。
 *
 * <p>{@link #postPendingDropshipCosts}：开关 {@code settlement.dropship-cost} 打开前已暂存的直发成本与索赔结果按暂存补出凭证。凭证来源键与实时路径相同
 * （每个包裹 {@code settlement:dropship-cogs:<包裹号>}、每张索赔 {@code settlement:supplier-claim:<索赔单号>}），重复执行不重复记账。开关关闭时
 * {@link SettlementError#SETTLE_DROPSHIP_COST_DISABLED}：先打开开关再补记，免得补完之后新到的又只暂存。
 */
public interface SettlementOpsApi {

    /**
     * @param asOf 只补采购单实付受理时间、索赔结算时间不晚于此刻的暂存；空 = 现在
     */
    DropshipBackfillResult postPendingDropshipCosts(Instant asOf);

    /**
     * @param deliveries 本次配对过的发货单数
     * @param packagesPosted 本次确认成本的包裹数（含金额为 0、不出凭证的）
     * @param journals 本次新写的凭证数（包裹成本 + 索赔冲减）
     * @param claimsPosted 本次处理的索赔结果数（含补发、驳回等无需凭证的）
     * @param pendingPackages 补记后仍待配对的包裹数（采购单实付未到）
     */
    record DropshipBackfillResult(
            int deliveries, int packagesPosted, int journals, int claimsPosted, long pendingPackages) {}
}
