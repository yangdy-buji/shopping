package com.yuanyuan.product.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 价格写接口（价格模型“服务接口”PriceSellerApi）：商家视角（一期由管理后台以 seller_id = 1 调用）与 Agent 工具共用同一套护栏。
 * 相对设计签名的补充：命令与方法带 operatorId（price_change_request.operator_id、price_change_log.operator_id 非空）；
 * 新增 {@link #getOfferPrices} 供价格管理页展示全部价格行。
 */
public interface PriceSellerApi {

    /**
     * 幂等键 cmd.requestId：同一 requestId 重复调用返回首次结果。未触发护栏立即写入；触发拦截项（低于最低价、高于最高价）
     * 该条为 REJECTED；触发其他项返回 NEED_CONFIRM 或 PENDING_APPROVAL，确认或审批通过后才写 offer_price。
     */
    PriceChangeResult changePrices(long sellerId, ChangePriceCommand cmd);

    /** 二次确认：把该 requestId 下 NEED_CONFIRM 的条目写入；PENDING_APPROVAL 的条目仍须审批。 */
    PriceChangeResult confirmChanges(long sellerId, String requestId, long operatorId);

    /**
     * 批量改价预览（不落库）：影响 offer 数、平均变动幅度（%）、需要关注的条目（flagged）：触发护栏的条目，以及带设价提示的条目
     * （低于 $0.50，变更 iteration-5 #782；只有提示的条目 status 为 APPLIED、hits 为空，不需确认或审批）。
     */
    BatchPricePreview previewBatch(long sellerId, ChangePriceCommand cmd);

    /**
     * 限时价排期（经同一套护栏）。返回 offer_price.id；触发护栏时抛 PRICE_GUARDRAIL_CONFIRM_REQUIRED（details 带 requestId、
     * status、hits），改价单已落库，可用 {@link #confirmChanges} 确认或等待审批；拦截项抛 PRICE_GUARDRAIL_BLOCKED。
     */
    long scheduleSale(long sellerId, ScheduleSaleCommand cmd);

    /** 取消未结束的限时价；进行中的限时价取消后立即恢复标准售价并发 PriceChanged。 */
    void cancelSale(long sellerId, long priceId, long operatorId);

    /** 提交 MSRP（必须附依据），进入待核验；核验通过前不作划线价。 */
    long submitMsrp(long sellerId, long offerId, Money msrp, String evidenceRef, long operatorId);

    PageResult<PriceChangeLogView> listChangeLog(long sellerId, long offerId, PageQuery page);

    /** offer 的全部未取消价格行、参考价与当前价格版本。 */
    OfferPricesView getOfferPrices(long sellerId, long offerId);

    /**
     * @param requestId 调用方幂等键（≤ 64 字符）
     * @param items 最多 200 条
     */
    record ChangePriceCommand(
            String requestId, ChangeSource source, String reason, List<PriceItem> items, long operatorId) {}

    /**
     * @param startAt REGULAR 为计划生效时刻（空为立即）；SALE 必填
     * @param endAt REGULAR 必须为空；SALE 必填
     */
    record PriceItem(long offerId, PriceType type, Money amount, Instant startAt, Instant endAt) {}

    record ScheduleSaleCommand(
            String requestId, long offerId, Money amount, Instant startAt, Instant endAt, long operatorId) {}

    record PriceChangeResult(String requestId, List<PriceItemResult> items) {}

    /**
     * @param changeRequestId price_change_request.id（审批用）；预览时为 0
     * @param hints 不拦截的设价提示（如低于银行卡最低扣款，变更 iteration-5 #782）：与状态无关，按金额计算，不影响是否生效
     */
    record PriceItemResult(
            long offerId,
            PriceType type,
            ChangeRequestStatus status,
            List<GuardrailHit> hits,
            String message,
            long changeRequestId,
            List<PriceHint> hints) {

        public PriceItemResult {
            hints = hints == null ? List.of() : List.copyOf(hints);
        }

        public PriceItemResult(
                long offerId,
                PriceType type,
                ChangeRequestStatus status,
                List<GuardrailHit> hits,
                String message,
                long changeRequestId) {
            this(offerId, type, status, hits, message, changeRequestId, List.of());
        }
    }

    /** @param flagged 触发护栏或带设价提示（hints）的条目 */
    record BatchPricePreview(int affectedOffers, BigDecimal avgChangePct, List<PriceItemResult> flagged) {}

    record PriceChangeLogView(
            long id,
            long offerId,
            PriceType priceType,
            Money oldAmount,
            Money newAmount,
            Instant effectiveAt,
            ChangeSource source,
            Long requestRef,
            long operatorId,
            String reason,
            long priceVersion,
            Instant createdAt) {}

    /**
     * @param status SCHEDULED / ACTIVE / EXPIRED
     * @param msrpVerifyStatus 仅 MSRP：PENDING / VERIFIED / REJECTED
     */
    record PriceLineView(
            long priceId,
            PriceType type,
            Money amount,
            Instant startAt,
            Instant endAt,
            String status,
            String msrpVerifyStatus,
            String evidenceRef,
            long createdBy,
            Long approvedBy,
            Instant createdAt) {}

    /** 每晚计算的参考价；尚未计算时 computedAt 为空。 */
    record ReferencePriceView(
            Money wasPrice, int wasDays, int saleDays90, boolean wasEligible, Money msrp, Instant computedAt) {}

    record OfferPricesView(
            long offerId, long productId, long priceVersion, List<PriceLineView> lines, ReferencePriceView reference) {}
}
