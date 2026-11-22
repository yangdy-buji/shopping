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
import com.yuanyuan.payment.api.PaymentAdminApi;
import com.yuanyuan.payment.api.PaymentAdminApi.DisputeDetailView;
import com.yuanyuan.spi.BizContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code dispute.evidence.prepare} 拒付证据整理（平台 SPI 计划 AI1 第三批；AI 自动化页「售后与客服 → 拒付证据整理与提交：有法律效力，提交前人看」）：
 * 经 {@link PaymentAdminApi#saveDisputeEvidence} <b>只保存草稿</b>；提交（{@code submitDisputeEvidence}）永远由人在拒付页做。
 *
 * <ul>
 *   <li>输入：disputeNo、fields（渠道证据字段名 → 文本）：AI 写 {@code product_description}、{@code uncategorized_text}（抗辩说明），代码从订单填
 *       {@code shipping_carrier}、{@code shipping_tracking_number}、{@code shipping_date}；
 *   <li>校验：拒付存在、未提交证据、未结案；字段名都在渠道允许的字段里；文字非空、不超长、无个人信息与链接（姓名、地址等由人从订单补）；
 *   <li>执行：与当前草稿合并，<b>只填空着的字段</b>（不覆盖人已写的）；回滚句柄 = 执行前的草稿与本次写入后的草稿，撤销时当前草稿已不是本次写入的
 *       （人又改过、或已提交）即 {@code AGT_ROLLBACK_CONFLICT}；
 *   <li>风险四问：有法律风险 → L1；可撤回（删回原草稿），限额键 {@code perDay}。
 * </ul>
 */
@Component
class DisputeEvidenceAction implements AgentAction<DisputeEvidenceAction.Input, DisputeEvidenceAction.Output> {

    static final String CODE = "dispute.evidence.prepare";
    static final Set<String> TEXT_FIELDS = Set.of("product_description", "uncategorized_text");
    static final Set<String> CLOSED = Set.of("WON", "LOST", "ACCEPTED");

    record Input(String disputeNo, Map<String, String> fields) {}

    record Output(String disputeNo, String previousJson, String savedJson) {}

    private final PaymentAdminApi payments;
    private final JsonMapper json = JsonMapper.builder().build();

    DisputeEvidenceAction(PaymentAdminApi payments) {
        this.payments = payments;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "拒付证据整理（草稿）";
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
        return new RiskProfile(false, false, false, true);
    }

    @Override
    public ValidationResult validate(Input in, BizContext biz) {
        Optional<DisputeDetailView> d = find(in.disputeNo());
        if (d.isEmpty()) {
            return ValidationResult.fail("dispute.notFound");
        }
        List<String> errors = new ArrayList<>();
        if (d.get().dispute().evidenceSubmittedAt() != null
                || CLOSED.contains(d.get().dispute().status())) {
            errors.add("dispute.closed");
        }
        if (in.fields() == null || in.fields().isEmpty()) {
            errors.add("fields.blank");
            return new ValidationResult(errors);
        }
        List<String> allowed = payments.evidenceFields();
        for (Map.Entry<String, String> e : in.fields().entrySet()) {
            if (!allowed.contains(e.getKey())) {
                errors.add("field.notAllowed");
                break;
            }
        }
        for (String f : TEXT_FIELDS) {
            String v = in.fields().get(f);
            if (v != null) {
                int max = f.equals("product_description")
                        ? SkillOutputCheck.DESCRIPTION_MAX
                        : SkillOutputCheck.REBUTTAL_MAX;
                for (String err : ReplyRules.evidenceText(v, max)) {
                    if (!errors.contains(err)) {
                        errors.add(err);
                    }
                }
            }
        }
        return new ValidationResult(errors);
    }

    @Override
    public DryRunResult dryRun(Input in) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("disputeNo", in.disputeNo());
        details.putAll(in.fields() == null ? Map.of() : in.fields());
        return new DryRunResult(
                "dispute:" + in.disputeNo(),
                "evidence draft: "
                        + String.join(
                                ", ",
                                in.fields() == null ? List.of() : in.fields().keySet()),
                details,
                null,
                null);
    }

    @Override
    public Output execute(Input in, String idempotencyKey, long operatorId) {
        DisputeDetailView d = payments.getDispute(in.disputeNo());
        Map<String, String> previous = d.evidenceDraft() == null ? Map.of() : d.evidenceDraft();
        Map<String, String> merged = new LinkedHashMap<>(previous);
        in.fields().forEach((k, v) -> {
            String cur = merged.get(k);
            if (cur == null || cur.isBlank()) {
                merged.put(k, v.strip());
            }
        });
        DisputeDetailView saved = payments.saveDisputeEvidence(in.disputeNo(), merged, operatorId);
        return new Output(
                in.disputeNo(),
                json.writeValueAsString(previous),
                json.writeValueAsString(saved.evidenceDraft() == null ? merged : saved.evidenceDraft()));
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("disputeNo", out.disputeNo());
        data.put("previous", out.previousJson());
        data.put("saved", out.savedJson());
        return Optional.of(new RollbackHandle(data));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        DisputeDetailView d =
                find(handle.get("disputeNo")).orElseThrow(() -> new BizException(AgentError.AGT_ROLLBACK_CONFLICT));
        Map<String, String> saved = json.readValue(handle.get("saved"), new TypeReference<Map<String, String>>() {});
        Map<String, String> current = d.evidenceDraft() == null ? Map.of() : d.evidenceDraft();
        if (d.dispute().evidenceSubmittedAt() != null || !current.equals(saved)) {
            throw new BizException(AgentError.AGT_ROLLBACK_CONFLICT);
        }
        Map<String, String> previous =
                json.readValue(handle.get("previous"), new TypeReference<Map<String, String>>() {});
        payments.saveDisputeEvidence(handle.get("disputeNo"), previous, operatorId);
    }

    private Optional<DisputeDetailView> find(String disputeNo) {
        if (disputeNo == null || disputeNo.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(payments.getDispute(disputeNo));
        } catch (BizException e) {
            return Optional.empty();
        }
    }
}
