package com.yuanyuan.agent.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.agent.domain.ReplyRules;
import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.trade.api.OpsOrderApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 客服回复（平台 SPI 计划 AI1 步骤 2；AI 自动化页「售后与客服」）：{@code cs.reply.order-status}（订单状态类，起始 L1、目标 L2）与
 * {@code cs.reply.general}（其他工单，L1、目标仍 L1）。执行 = {@link OpsCaseApi#addNote}（visibleTo = REQUESTER）：与客服在工单页回复同一入口，
 * 记首次响应并发 {@code CaseReplied} 通知买家；人批准时以批准人的身份发出（AI1-2：确认前不另标 AI 生成）。
 *
 * <ul>
 *   <li>输入：{@code caseNo}、{@code content}、{@code citedOrderNos}（回复里提到的订单号）；
 *   <li>校验（AI 输出与人修改后各跑一次）：工单存在、未解决 / 关闭；正文过 {@link ReplyRules#caseReply}（空、超长、个人信息、链接、承诺性措辞）；
 *       提到的订单号只能是工单关联的订单、其父单或其包裹号（引用对象必须能查到）；订单状态类回复要求工单关联了订单；
 *   <li>限额键 {@code perDay}；风险四问：对外可见、发出去收不回 → 不可回滚，起始不超过 L1。
 * </ul>
 */
final class CsReplyActions {

    private CsReplyActions() {}

    record Input(String caseNo, String content, List<String> citedOrderNos) {}

    record Output(String caseNo) {}

    abstract static class Base implements AgentAction<Input, Output> {

        private final OpsCaseApi cases;
        private final OpsOrderApi orders;

        Base(OpsCaseApi cases, OpsOrderApi orders) {
            this.cases = cases;
            this.orders = orders;
        }

        /** 订单状态类：工单必须关联订单。 */
        abstract boolean requiresOrder();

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
            return new RiskProfile(true, false, true, false);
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
            Set<String> known = knownRefs(c.get());
            if (requiresOrder() && known.isEmpty()) {
                errors.add("order.missing");
            }
            for (String e : ReplyRules.caseReply(input.content(), known)) {
                if (!errors.contains(e)) {
                    errors.add(e);
                }
            }
            for (String cited : input.citedOrderNos() == null ? List.<String>of() : input.citedOrderNos()) {
                if (!known.contains(cited == null ? "" : cited.strip()) && !errors.contains("order.unknown")) {
                    errors.add("order.unknown");
                }
            }
            return new ValidationResult(errors);
        }

        @Override
        public DryRunResult dryRun(Input input) {
            String content = input.content() == null ? "" : input.content().strip();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("caseNo", input.caseNo());
            details.put("visibleTo", "REQUESTER");
            details.put("content", content);
            String summary = content.length() <= 80 ? content : content.substring(0, 80) + "…";
            return new DryRunResult("case:" + input.caseNo(), summary, details, null, null);
        }

        @Override
        public Output execute(Input input, String idempotencyKey, long operatorId) {
            cases.addNote(input.caseNo(), input.content().strip(), "REQUESTER", operatorId);
            return new Output(input.caseNo());
        }

        @Override
        public Optional<RollbackHandle> rollbackHandle(Output output) {
            return Optional.empty();
        }

        @Override
        public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
            throw new UnsupportedOperationException("customer-visible replies cannot be rolled back");
        }

        /** 工单关联的订单号、父单号与包裹号（查不到订单时为空）。 */
        Set<String> knownRefs(CaseDetailView c) {
            Set<String> out = new LinkedHashSet<>();
            String orderNo = CaseRefs.orderNo(c);
            if (orderNo.isEmpty()) {
                return out;
            }
            try {
                var d = orders.detail(orderNo);
                out.add(d.orderNo());
                if (d.parentOrderNo() != null) {
                    out.add(d.parentOrderNo());
                }
                if (d.packages() != null) {
                    d.packages().stream()
                            .map(p -> p.packageNo())
                            .filter(p -> p != null && !p.isBlank())
                            .forEach(out::add);
                }
            } catch (BizException e) {
                return Set.of();
            }
            return out;
        }
    }

    @Component
    static class OrderStatus extends Base {

        static final String CODE = "cs.reply.order-status";

        OrderStatus(OpsCaseApi cases, OpsOrderApi orders) {
            super(cases, orders);
        }

        @Override
        public String code() {
            return CODE;
        }

        @Override
        public String name() {
            return "回复订单状态类工单";
        }

        @Override
        boolean requiresOrder() {
            return true;
        }
    }

    @Component
    static class General extends Base {

        static final String CODE = "cs.reply.general";

        General(OpsCaseApi cases, OpsOrderApi orders) {
            super(cases, orders);
        }

        @Override
        public String code() {
            return CODE;
        }

        @Override
        public String name() {
            return "回复其他工单";
        }

        @Override
        boolean requiresOrder() {
            return false;
        }
    }
}
