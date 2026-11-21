package com.yuanyuan.selection.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.application.DecisionTargets;
import com.yuanyuan.selection.application.ReviewAdoption;
import com.yuanyuan.selection.application.ReviewAdoption.RetitleRequest;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ReviewRow;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * 动作 {@code listing.retitle}「复盘后改标题、主图」（平台 SPI 计划 AGW，接 X4 #668；AI 自动化页「选品与商品」，起始 L1）。
 *
 * <ul>
 *   <li>校验：复盘开关、卡片未处理且建议为 ADJUST、本商品近 7 天的调整次数未到策略 {@code perProductPerWeek}（L1 时网关不计数，这里自查）；
 *       标题红线、主图只能选商品已有图片在执行时由 X4 的逻辑检查；
 *   <li>执行：X4 的调整 = 商品修改建议（走商品审核，不绕过），卡片 ADOPTED；
 *   <li>限额键：{@code perProductPerWeek}（COUNT_PER_TARGET_PER_WEEK，对象 {@code product:<id>}）；风险四问：买家看得到 → 起始不超过 L1；
 *   <li>回滚：再提一条修改建议恢复旧标题与旧主图；商品当前标题已不是本次改成的（建议未通过或被改过）时 AGT_ROLLBACK_CONFLICT。
 * </ul>
 *
 * <p>复盘页「采纳」ADJUST 目前仍直接执行（同一段逻辑，提交即是修改建议、由商品审核把关），改为经网关须改 X4 现有断言，待用户确认（设计变更 platform-spi AGW）。
 */
@Component
class ListingRetitleAction implements AgentAction<RetitleRequest, ListingRetitleAction.Output> {

    record Output(
            long reviewId,
            long productId,
            String oldTitle,
            String oldMainImage,
            String newTitle,
            String newMainImage) {}

    private final ReviewAdoption adoption;

    ListingRetitleAction(ReviewAdoption adoption) {
        this.adoption = adoption;
    }

    @Override
    public String code() {
        return ReviewAdoption.RETITLE;
    }

    @Override
    public String name() {
        return "复盘后改标题、主图";
    }

    @Override
    public Class<RetitleRequest> inputType() {
        return RetitleRequest.class;
    }

    @Override
    public LimitSpec limits() {
        return new LimitSpec(Map.of("perProductPerWeek", LimitKind.COUNT_PER_TARGET_PER_WEEK));
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(false, false, true, false);
    }

    @Override
    public ValidationResult validate(RetitleRequest input, BizContext biz) {
        try {
            adoption.checkAdjust(input.reviewId());
            return ValidationResult.ok();
        } catch (BizException e) {
            return ValidationResult.fail(e.code());
        }
    }

    @Override
    public DryRunResult dryRun(RetitleRequest input) {
        ReviewRow r = adoption.checkAdjust(input.reviewId());
        Map<String, String> p = adoption.adjustPreview(r, input.title(), input.mainImageUrl());
        Map<String, Object> details = new LinkedHashMap<>(p);
        details.put("reviewId", String.valueOf(r.id()));
        String summary = p.containsKey("newTitle")
                ? "\"" + p.getOrDefault("oldTitle", "") + "\" → \"" + p.get("newTitle") + "\""
                : "main image → " + p.getOrDefault("newMainImage", "");
        return new DryRunResult(DecisionTargets.product(r.productId()), summary, details, null, null);
    }

    @Override
    public Output execute(RetitleRequest input, String idempotencyKey, long operatorId) {
        ReviewRow r = adoption.checkAdjust(input.reviewId());
        ObjectNode result =
                adoption.adopt(r.id(), input.note(), input.title(), input.mainImageUrl(), input.operatorId());
        return new Output(
                r.id(),
                r.productId(),
                text(result.path("rollback").path("title")),
                text(result.path("rollback").path("mainImage")),
                text(result.path("changed").path("title")),
                text(result.path("changed").path("mainImage")));
    }

    private static String text(tools.jackson.databind.JsonNode n) {
        return n.isMissingNode() || n.isNull() ? null : n.asString();
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("reviewId", String.valueOf(out.reviewId()));
        data.put("productId", String.valueOf(out.productId()));
        if (out.newTitle() != null) {
            data.put("oldTitle", out.oldTitle());
            data.put("newTitle", out.newTitle());
        }
        if (out.newMainImage() != null && out.oldMainImage() != null) {
            data.put("oldMainImage", out.oldMainImage());
        }
        return Optional.of(new RollbackHandle(data));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        adoption.revertAdjust(
                Long.parseLong(handle.get("reviewId")),
                Long.parseLong(handle.get("productId")),
                handle.get("oldTitle"),
                handle.get("oldMainImage"),
                handle.get("newTitle"),
                operatorId);
    }
}
