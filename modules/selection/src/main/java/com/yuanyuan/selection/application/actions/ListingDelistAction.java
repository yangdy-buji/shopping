package com.yuanyuan.selection.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.selection.application.DecisionTargets;
import com.yuanyuan.selection.application.ReviewAdoption;
import com.yuanyuan.selection.application.ReviewAdoption.DelistRequest;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ListedRow;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ReviewRow;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * 动作 {@code listing.delist}「复盘后下架滞销品」（平台 SPI 计划 AGW，接 X4 #668；AI 自动化页「选品与商品」，起始 L1）。复盘卡片「采纳」DELIST 经它。
 *
 * <ul>
 *   <li>校验：复盘开关、卡片未处理且建议为 DELIST、实例未下架（原因码 = SEL_ 错误码）；
 *   <li>执行：X4 的下架（{@code OfferSellerApi.offShelf}：已付款未发货照常履约，发 OfferChanged(OFF_SHELF)；实例 DELISTED；卡片 ADOPTED）；
 *   <li>限额键：{@code perDay}（COUNT_PER_DAY，L2 以上时用）；风险四问：可撤回（重新上架）、不涉及金额、买家看得到 → 起始不超过 L1；
 *   <li>回滚：offer 重新上架、实例回到 LISTED；offer 已不是下架状态（被人改过）时 AGT_ROLLBACK_CONFLICT。执行时本来就已下架的不给回滚句柄。
 * </ul>
 */
@Component
class ListingDelistAction implements AgentAction<DelistRequest, ListingDelistAction.Output> {

    static final long SELLER_ID = 1L;

    record Output(long reviewId, long listingId, long offerId, boolean alreadyOff) {}

    private final ReviewAdoption adoption;
    private final OfferSellerApi offers;

    ListingDelistAction(ReviewAdoption adoption, OfferSellerApi offers) {
        this.adoption = adoption;
        this.offers = offers;
    }

    @Override
    public String code() {
        return ReviewAdoption.DELIST;
    }

    @Override
    public String name() {
        return "复盘后下架滞销品";
    }

    @Override
    public Class<DelistRequest> inputType() {
        return DelistRequest.class;
    }

    @Override
    public LimitSpec limits() {
        return new LimitSpec(Map.of("perDay", LimitKind.COUNT_PER_DAY));
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(false, false, true, false);
    }

    @Override
    public ValidationResult validate(DelistRequest input, BizContext biz) {
        try {
            adoption.checkDelist(input.reviewId());
            return ValidationResult.ok();
        } catch (BizException e) {
            return ValidationResult.fail(e.code());
        }
    }

    @Override
    public DryRunResult dryRun(DelistRequest input) {
        ReviewRow r = adoption.checkDelist(input.reviewId());
        ListedRow l = adoption.listing(r);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reviewId", String.valueOf(r.id()));
        details.put("period", r.period());
        details.put("verdict", r.verdict());
        details.put("offerId", String.valueOf(r.offerId()));
        details.put("productId", String.valueOf(r.productId()));
        details.put("listingId", String.valueOf(l.listingId()));
        return new DryRunResult(
                DecisionTargets.review(r.id()),
                "offer " + r.offerId() + " → OFF_SHELF (" + r.period() + " " + r.verdict() + ")",
                details,
                null,
                null);
    }

    @Override
    public Output execute(DelistRequest input, String idempotencyKey, long operatorId) {
        ReviewRow r = adoption.checkDelist(input.reviewId());
        long listingId = r.listingId();
        ObjectNode result = adoption.adopt(r.id(), input.note(), null, null, input.operatorId());
        return new Output(
                r.id(), listingId, r.offerId(), result.path("alreadyOff").asBoolean(false));
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        if (out.alreadyOff()) {
            return Optional.empty();
        }
        Map<String, String> data = new LinkedHashMap<>();
        data.put("reviewId", String.valueOf(out.reviewId()));
        data.put("listingId", String.valueOf(out.listingId()));
        data.put("offerId", String.valueOf(out.offerId()));
        return Optional.of(new RollbackHandle(data));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        long offerId = Long.parseLong(handle.get("offerId"));
        BatchResult b = offers.onShelf(SELLER_ID, List.of(offerId));
        if (b.failed().containsKey(offerId)) {
            // 已不是下架状态（被人重新上架或改过）：不覆盖
            throw new BizException(AgentError.AGT_ROLLBACK_CONFLICT);
        }
        adoption.relist(Long.parseLong(handle.get("listingId")));
    }
}
