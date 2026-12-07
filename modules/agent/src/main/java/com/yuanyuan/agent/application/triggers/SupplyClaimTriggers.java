package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.agent.application.skills.SkillRunner;
import com.yuanyuan.agent.application.skills.SkillRunner.Outcome;
import com.yuanyuan.agent.application.skills.TriggerSubmitter;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.agent.domain.DigestNumbers;
import com.yuanyuan.agent.domain.SkillOutputCheck.Facts;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.supply.api.SupplyClaimApi;
import com.yuanyuan.supply.api.SupplyClaimApi.ClaimLineView;
import com.yuanyuan.supply.api.SupplyClaimApi.ClaimView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 索赔提交建议（平台 SPI 计划 AI1 动作 21 {@code supply.claim.submit}，platform-spi #914 起）：供应链没有「索赔草稿建立」事件（S6 的售后监听器
 * 直接写草稿并开 CLAIM_PENDING「待提交索赔」工单），同 #581 改为 worker 定时扫描（{@code agent.supply-claim-scan}，每小时）。
 *
 * <p>草稿（DRAFT）且供应商有索赔端口的 → 技能 {@code supply-claim}（确认 REFUND / RESHIP、写给供应商的说明）→ 提交（L1，进「待我处理」）。
 * 金额由代码给：退款取草稿的可赔上限（所选行采购实付），补发为空；证据由批准人补。事实全部来自供应链模块（原因码、件数、金额），不含外部自由文本
 * （{@code taintedInput = false}）。线下索赔（供应商没有索赔端口）、AI 判转人的不生成动作；同一索赔按 {@code supply.claim:<索赔号>} 幂等，提交过的不再调 AI。
 */
@Component
public class SupplyClaimTriggers {

    static final int SCAN_LIMIT = 50;
    static final Set<String> TYPES = Set.of("REFUND", "RESHIP");

    private static final Logger log = LoggerFactory.getLogger(SupplyClaimTriggers.class);

    private final SupplyClaimApi claims;
    private final SkillRunner runner;
    private final TriggerSubmitter submitter;
    private final ScanMemo memo;

    SupplyClaimTriggers(SupplyClaimApi claims, SkillRunner runner, TriggerSubmitter submitter, ScanMemo memo) {
        this.memo = memo;
        this.claims = claims;
        this.runner = runner;
        this.submitter = submitter;
    }

    /** 扫一轮索赔草稿，返回提交的条数。 */
    public int draftClaimSubmissions() {
        AgentSkill skill = AgentSkill.SUPPLY_CLAIM;
        if (!runner.enabled(skill) || !submitter.gatewayOn()) {
            runner.count(skill, "disabled");
            return 0;
        }
        BizContext biz = TriggerSubmitter.biz(null);
        int submitted = 0;
        ScanMemo.Round round = memo.round();
        for (ClaimView c : claims.list("DRAFT", SCAN_LIMIT)) {
            String key = "supply.claim:" + c.claimNo();
            if (c.offline()
                    || !c.supportsClaims()
                    || c.maxAmount() == null
                    || submitter.alreadySubmitted(key)
                    || memo.settled(key)) {
                continue;
            }
            if (!round.take()) {
                break;
            }
            try {
                List<String> numbers = new ArrayList<>();
                Map<String, String> vars = new LinkedHashMap<>();
                vars.put("claimFacts", facts(c, numbers));
                vars.put(
                        "allowedTypes",
                        String.join(", ", TYPES.stream().sorted().toList()));
                // 说明里不得出现任何单号（knownRefs 为空：像单号的记号一律作废）
                Facts facts = new Facts(Set.of(), List.of(), false, TYPES, numbers);
                Optional<Outcome> o = runner.run(skill, biz, vars, facts);
                if (o.isEmpty()) {
                    memo.failed(key, skill);
                    continue;
                }
                if (!o.get().result().actionable()) {
                    memo.noAction(key, skill);
                    continue;
                }
                String type = o.get().result().text("type");
                String description = o.get().result().text("description").strip();
                Map<String, Object> input = new LinkedHashMap<>();
                input.put("claimNo", c.claimNo());
                input.put("type", type);
                input.put("amount", "REFUND".equals(type) ? c.maxAmount().amount() : null);
                input.put("description", description);
                input.put("evidenceUrls", List.of());
                if (submitter
                        .submit(
                                skill,
                                "supply.claim.submit",
                                biz,
                                input,
                                null,
                                o.get().callId(),
                                key,
                                false)
                        .isPresent()) {
                    submitted++;
                }
            } catch (RuntimeException ex) {
                memo.failed(key, skill);
                runner.count(skill, "error");
                log.warn(
                        "supply claim draft failed for claim {}: {}",
                        c.claimNo(),
                        ex.getClass().getSimpleName());
            }
        }
        return submitted;
    }

    /**
     * 索赔事实：供应商、原因码、建议类型、各行件数（按序号，不给内部行号）、可赔上限；不给采购单号、索赔号与行 id（雪花数字可能恰好通过卡号校验，被个人信息守卫拦下；
     * 供应商按索赔请求里的订单引用对应，说明里不需要单号），也不给售后单里的买家信息。
     */
    static String facts(ClaimView c, List<String> numbers) {
        StringBuilder sb = new StringBuilder();
        sb.append("supplier: ").append(c.supplierName());
        sb.append("\nreason code: ").append(c.reasonCode() == null ? "-" : c.reasonCode());
        sb.append("\nsuggested type: ").append(c.type());
        int units = 0;
        int n = 0;
        for (ClaimLineView l : c.lines()) {
            n++;
            units += l.quantity();
            sb.append("\nline ").append(n).append(": ").append(l.quantity()).append(" unit(s)");
            numbers.add(String.valueOf(n));
            numbers.add(String.valueOf(l.quantity()));
        }
        sb.append("\nunits claimed: ").append(units);
        numbers.add(String.valueOf(units));
        String max = DigestNumbers.money(c.maxAmount());
        sb.append("\npurchase cost of the claimed lines: ").append(max);
        numbers.add(max);
        return sb.toString();
    }
}
