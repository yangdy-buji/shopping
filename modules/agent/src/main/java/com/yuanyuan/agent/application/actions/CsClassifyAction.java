package com.yuanyuan.agent.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.agent.domain.ReplyRules;
import com.yuanyuan.agent.domain.SkillOutputCheck;
import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.spi.BizContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * {@code cs.classify} 工单分类、摘要与关联订单（平台 SPI 计划 AI1 步骤 3，内部类直接 L2；AI 自动化页「售后与客服 → 工单分类、摘要、关联订单」）：
 * 写一条只有内部可见的备注（{@link OpsCaseApi#addNote}，visibleTo = INTERNAL），格式固定：
 * {@code [AI] category=…; intent=…; wantsHuman=…; order=…; summary: …}。不改工单状态、不分派、不调 {@code linkOrder}（关联订单要校验请求方归属，
 * 由人在工单页确认，platform-spi #563）。
 *
 * <ul>
 *   <li>校验：工单存在且未关闭；类别与意图在枚举里；摘要非空、≤ 300 字、无个人信息；订单号只能是工单已关联的订单（引用对象必须能查到）；
 *   <li>限额键 {@code perDay}；风险四问全低（内部可见、可撤回、不涉及金额、无法律风险）→ 迁移起始 L2。读过买家留言的提交被网关压到 L1
 *       （外部文本护栏，platform-spi #564）；
 *   <li>回滚：再写一条内部备注 {@code [AI] classification withdrawn}（备注不能删，撤销 = 更正）。
 * </ul>
 */
@Component
class CsClassifyAction implements AgentAction<CsClassifyAction.Input, CsClassifyAction.Output> {

    static final String CODE = "cs.classify";
    static final Set<String> CATEGORIES =
            Set.of("ORDER_STATUS", "RETURN_REFUND", "PRODUCT_QUESTION", "PAYMENT", "ACCOUNT", "COMPLAINT", "OTHER");
    static final Set<String> INTENTS = Set.of("ORDER_STATUS", "HOW_TO_RETURN", "OTHER");
    static final String WITHDRAWN = "[AI] classification withdrawn";

    record Input(String caseNo, String category, String intent, boolean wantsHuman, String summary, String orderNo) {}

    record Output(String caseNo, String note) {}

    private final OpsCaseApi cases;

    CsClassifyAction(OpsCaseApi cases) {
        this.cases = cases;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "工单分类与摘要";
    }

    @Override
    public Class<Input> inputType() {
        return Input.class;
    }

    @Override
    public LimitSpec limits() {
        return new LimitSpec(Map.of("perDay", LimitKind.COUNT_PER_DAY));
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(false, false, false, false);
    }

    @Override
    public ValidationResult validate(Input input, BizContext biz) {
        Optional<CaseDetailView> c = CaseRefs.find(cases, input.caseNo());
        if (c.isEmpty()) {
            return ValidationResult.fail("case.notFound");
        }
        List<String> errors = new ArrayList<>();
        if (CaseRefs.closed(c.get())) {
            errors.add("case.closed");
        }
        if (!CATEGORIES.contains(input.category()) || !INTENTS.contains(input.intent())) {
            errors.add("label.invalid");
        }
        errors.addAll(ReplyRules.internalSummary(input.summary(), SkillOutputCheck.CLASSIFY_SUMMARY_MAX));
        String orderNo = input.orderNo() == null ? "" : input.orderNo().strip();
        if (!orderNo.isEmpty() && !orderNo.equals(CaseRefs.orderNo(c.get()))) {
            errors.add("order.unknown");
        }
        return new ValidationResult(errors);
    }

    @Override
    public DryRunResult dryRun(Input input) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("caseNo", input.caseNo());
        details.put("category", input.category());
        details.put("intent", input.intent());
        details.put("wantsHuman", input.wantsHuman());
        details.put("orderNo", input.orderNo() == null ? "" : input.orderNo());
        details.put("note", note(input));
        return new DryRunResult(
                "case:" + input.caseNo(), input.category() + " / " + input.intent(), details, null, null);
    }

    @Override
    public Output execute(Input input, String idempotencyKey, long operatorId) {
        String note = note(input);
        cases.addNote(input.caseNo(), note, "INTERNAL", operatorId);
        return new Output(input.caseNo(), note);
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        return Optional.of(new RollbackHandle(Map.of("caseNo", out.caseNo())));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        String caseNo = handle.get("caseNo");
        if (CaseRefs.find(cases, caseNo).isEmpty()) {
            throw new BizException(AgentError.AGT_ROLLBACK_CONFLICT);
        }
        cases.addNote(caseNo, WITHDRAWN, "INTERNAL", operatorId);
    }

    static String note(Input in) {
        String orderNo = in.orderNo() == null || in.orderNo().isBlank()
                ? "-"
                : in.orderNo().strip();
        return "[AI] category=" + in.category() + "; intent=" + in.intent() + "; wantsHuman=" + in.wantsHuman()
                + "; order=" + orderNo + "; summary: "
                + (in.summary() == null ? "" : in.summary().strip());
    }
}
