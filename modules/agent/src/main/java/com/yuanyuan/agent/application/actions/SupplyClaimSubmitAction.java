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
import com.yuanyuan.common.Money;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.supply.api.SupplyClaimApi;
import com.yuanyuan.supply.api.SupplyClaimApi.ClaimSubmitCommand;
import com.yuanyuan.supply.api.SupplyClaimApi.ClaimView;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code supply.claim.submit} 向供应商提交索赔（平台 SPI 计划 AI1 动作 21，S9 之后接入；AI 自动化页「订单、履约与供应链 → 向供应商提交索赔」，
 * 起始 L1、目标 L2；设计变更 platform-spi #914 起）：执行 = {@link SupplyClaimApi#submit}，与后台「供应商索赔」页的提交同一入口。
 *
 * <ul>
 *   <li>输入：claimNo、type（REFUND / RESHIP）、amount（退款时为请求金额，触发器取草稿的可赔上限；补发为空）、description（写给供应商的说明）、
 *       evidenceUrls（https 链接，AI 不给，批准人「修改后批准」时补）；
 *   <li>校验：索赔存在且为草稿、供应商有索赔端口（线下索赔走后台登记）、类型合法、<b>金额 ≤ 所选行采购实付</b>（代码按草稿的 maxAmount 重算，
 *       AI 自动化页护栏「金额不超过采购成本」；提交时 S9 再按供应商可赔上限卡一次）、说明非空不超长、无个人信息与链接、证据链接都是 https；
 *   <li>执行在网关事务之外（S9 的提交先在事务外调供应商、再开新事务写回，外层事务回滚不能丢掉已建的供应商索赔）；
 *   <li>回滚：<b>供应商受理前可撤回</b>——本地状态仍为 SUBMITTED 时经 {@link SupplyClaimApi#cancel} 撤销（供应商的 cancelClaim）；
 *       <b>供应商已受理（PROCESSING）及之后不可回滚</b>，撤销时 {@code AGT_ROLLBACK_CONFLICT}，只能在供应商侧处理；
 *   <li>风险四问：动钱（供应商退款入账、上限随采购单浮动不封顶）→ 起始不超过 L1；受理前可撤回 → 不算「收不回」；不对买家可见；限额键 {@code perDay}。
 * </ul>
 */
@Component
class SupplyClaimSubmitAction implements AgentAction<SupplyClaimSubmitAction.Input, SupplyClaimSubmitAction.Output> {

    static final String CODE = "supply.claim.submit";
    static final String DRAFT = "DRAFT";
    static final String SUBMITTED = "SUBMITTED";
    static final Set<String> TYPES = Set.of("REFUND", "RESHIP");

    record Input(String claimNo, String type, BigDecimal amount, String description, List<String> evidenceUrls) {}

    record Output(String claimNo, String status, String extClaimId) {}

    private final SupplyClaimApi claims;
    private final TransactionTemplate noTx;

    SupplyClaimSubmitAction(SupplyClaimApi claims, PlatformTransactionManager txManager) {
        this.claims = claims;
        this.noTx = new TransactionTemplate(txManager);
        this.noTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "向供应商提交索赔";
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
        return new RiskProfile(false, true, false, false);
    }

    @Override
    public ValidationResult validate(Input in, BizContext biz) {
        Optional<ClaimView> found = find(in.claimNo());
        if (found.isEmpty()) {
            return ValidationResult.fail("claim.notFound");
        }
        ClaimView c = found.get();
        List<String> errors = new ArrayList<>();
        if (!DRAFT.equals(c.status())) {
            errors.add("claim.notDraft");
        }
        if (c.offline() || !c.supportsClaims()) {
            errors.add("claim.unsupported");
        }
        String type = type(in);
        if (!TYPES.contains(type)) {
            errors.add("type.invalid");
        }
        BigDecimal amount = in.amount();
        if ("REFUND".equals(type) && (amount == null || amount.signum() <= 0)) {
            errors.add("amount.invalid");
        } else if (amount != null && amount.signum() < 0) {
            errors.add("amount.invalid");
        }
        if (amount != null
                && (c.maxAmount() == null || amount.compareTo(c.maxAmount().amount()) > 0)) {
            errors.add("amount.exceedsCost");
        }
        errors.addAll(ReplyRules.evidenceText(in.description(), SkillOutputCheck.CLAIM_DESCRIPTION_MAX));
        for (String url : in.evidenceUrls() == null ? List.<String>of() : in.evidenceUrls()) {
            if (!https(url)) {
                errors.add("evidence.invalid");
                break;
            }
        }
        return new ValidationResult(errors);
    }

    @Override
    public DryRunResult dryRun(Input in) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("claimNo", in.claimNo());
        details.put("type", type(in));
        details.put("amount", in.amount() == null ? "-" : in.amount().toPlainString());
        Optional<ClaimView> c = find(in.claimNo());
        c.ifPresent(v -> {
            details.put("supplier", v.supplierName());
            details.put("poNo", v.poNo());
            details.put("aftersaleNo", v.aftersaleNo());
            details.put("reasonCode", v.reasonCode());
            details.put(
                    "maxAmount",
                    v.maxAmount() == null ? "-" : v.maxAmount().amount().toPlainString());
            details.put(
                    "deadlineAt", v.deadlineAt() == null ? "-" : v.deadlineAt().toString());
        });
        int evidence = in.evidenceUrls() == null ? 0 : in.evidenceUrls().size();
        details.put(
                "evidence",
                evidence == 0 ? "none (add https links on approval if the supplier needs photos)" : evidence);
        details.put("description", in.description());
        String summary = type(in) + " claim " + in.claimNo()
                + (in.amount() == null ? "" : " $" + in.amount().toPlainString())
                + c.map(v -> " to " + v.supplierName()).orElse("");
        return new DryRunResult("supply-claim:" + in.claimNo(), summary, details, in.amount(), null);
    }

    @Override
    public Output execute(Input in, String idempotencyKey, long operatorId) {
        ClaimView view = noTx.execute(s -> {
            ClaimView c = claims.get(in.claimNo());
            Money amount = in.amount() == null
                    ? null
                    : Money.of(in.amount(), c.maxAmount().currency());
            return claims.submit(
                    in.claimNo(),
                    new ClaimSubmitCommand(
                            type(in),
                            amount,
                            null,
                            in.description().strip(),
                            in.evidenceUrls() == null ? List.of() : List.copyOf(in.evidenceUrls()),
                            operatorId));
        });
        return new Output(view.claimNo(), view.status(), view.extClaimId());
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        return Optional.of(new RollbackHandle(Map.of("claimNo", out.claimNo())));
    }

    /** 供应商受理前（本地仍为 SUBMITTED）撤回；已受理及之后不可回滚。 */
    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        ClaimView c = find(handle.get("claimNo")).orElseThrow(() -> new BizException(AgentError.AGT_ROLLBACK_CONFLICT));
        if (!SUBMITTED.equals(c.status())) {
            throw new BizException(AgentError.AGT_ROLLBACK_CONFLICT);
        }
        noTx.executeWithoutResult(s -> claims.cancel(c.claimNo(), operatorId));
    }

    private static String type(Input in) {
        return in.type() == null ? "" : in.type().strip().toUpperCase(Locale.ROOT);
    }

    private static boolean https(String url) {
        if (url == null) {
            return false;
        }
        try {
            URI u = URI.create(url.strip());
            return "https".equalsIgnoreCase(u.getScheme()) && u.getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private Optional<ClaimView> find(String claimNo) {
        if (claimNo == null || claimNo.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(claims.get(claimNo));
        } catch (BizException e) {
            return Optional.empty();
        }
    }
}
