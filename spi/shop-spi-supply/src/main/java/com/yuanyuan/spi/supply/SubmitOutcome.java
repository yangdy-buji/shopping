package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.time.Duration;
import java.util.List;

/**
 * 一次 {@link OrderPort#submit} 的结果（密封类型）。每种结果都带 {@link AdapterState}：平台每次原样落库，再次调用时传回。
 *
 * <ul>
 *   <li>{@link InProgress}：协议还没走完（多步创单、等文件回执、等人工），平台在 {@code retryAfter} 后续传；
 *   <li>{@link AwaitingPayment}：供应商已建单，等平台付款（{@link PaymentPort#pay}）；
 *   <li>{@link Accepted}：供应商已受理（已付款或无需平台付款），可能拆成多个订单；
 *   <li>{@link NeedsAction}：供应商拦截，需要人工处理后再续传或作废；
 *   <li>{@link Rejected}：供应商拒单，平台按原因码换源或转人工。
 * </ul>
 */
public sealed interface SubmitOutcome
        permits SubmitOutcome.InProgress,
                SubmitOutcome.AwaitingPayment,
                SubmitOutcome.Accepted,
                SubmitOutcome.NeedsAction,
                SubmitOutcome.Rejected {

    AdapterState state();

    /** 协议是否已走到平台要处理的结果（{@link InProgress} 之外都是）。 */
    default boolean settled() {
        return !(this instanceof InProgress);
    }

    record InProgress(AdapterState state, Duration retryAfter) implements SubmitOutcome {
        public InProgress {
            Models.required(state, "state");
            Models.required(retryAfter, "retryAfter");
            if (retryAfter.isNegative()) {
                throw Models.invalid("retryAfter must not be negative");
            }
        }
    }

    record AwaitingPayment(AdapterState state, SupplierOrderRef ref, Money payable) implements SubmitOutcome {
        public AwaitingPayment {
            Models.required(state, "state");
            Models.required(ref, "ref");
            Models.required(payable, "payable");
        }
    }

    record Accepted(AdapterState state, List<SupplierOrderRef> refs, CostBreakdown cost) implements SubmitOutcome {
        public Accepted {
            Models.required(state, "state");
            refs = Models.nonEmpty(refs, "refs");
            Models.required(cost, "cost");
        }
    }

    record NeedsAction(AdapterState state, List<Interception> reasons) implements SubmitOutcome {
        public NeedsAction {
            Models.required(state, "state");
            reasons = Models.nonEmpty(reasons, "reasons");
        }
    }

    record Rejected(AdapterState state, RejectReason reason) implements SubmitOutcome {
        public Rejected {
            Models.required(state, "state");
            Models.required(reason, "reason");
        }
    }
}
