package com.yuanyuan.payment.application;

import com.yuanyuan.payment.api.RefundExceptionAdminApi.Type;
import com.yuanyuan.payment.infrastructure.RefundExceptionMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundExceptionRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 退款异常登记（转人工，review 跟进 B，变更 iteration-4 #183–#185）：在调用方事务内 INSERT IGNORE（(refund_no, type) 唯一，webhook 重放与补拉只登记一次；
 * 已处理的超限 / 渠道已退待办再次发生时重新打开），新登记或重新打开在该事务提交后计数 shop_payment_refund_exceptions_total{type}（告警 shop-refund-exception），并记 error 日志（不含个人信息）。
 */
@Component
class RefundExceptions {

    private static final Logger log = LoggerFactory.getLogger(RefundExceptions.class);
    static final String METRIC = "shop_payment_refund_exceptions";

    private final PaySupport s;
    private final RefundExceptionMapper mapper;
    private final MeterRegistry meters;

    @Autowired
    RefundExceptions(PaySupport s, RefundExceptionMapper mapper, ObjectProvider<MeterRegistry> meters) {
        this(s, mapper, meters.getIfAvailable());
    }

    RefundExceptions(PaySupport s, RefundExceptionMapper mapper, MeterRegistry meters) {
        this.s = s;
        this.mapper = mapper;
        this.meters = meters;
    }

    /** 在当前事务内登记；@return 是否首次登记。 */
    boolean open(RefundOrderRow r, String attemptNo, Type type, String failCode) {
        RefundExceptionRow e = new RefundExceptionRow();
        e.id = s.ids.nextId();
        e.refundNo = r.refundNo;
        e.attemptNo = attemptNo;
        e.type = type.name();
        e.failCode = failCode == null || failCode.length() <= 64 ? failCode : failCode.substring(0, 64);
        e.amount = r.amount;
        e.currency = r.currency;
        e.createdAt = s.nowUtc();
        if (mapper.insertIgnore(e) == 0 && !reopened(e, type)) {
            return false;
        }
        log.error(
                "refund {} attempt {} needs manual handling: type={} code={} (admin: 支付与退款 · 退款异常)",
                r.refundNo,
                attemptNo,
                type,
                failCode);
        if (meters != null) {
            s.afterCommit(
                    "count refund exception",
                    () -> meters.counter(METRIC, "type", type.name()).increment());
        }
        return true;
    }

    /**
     * 已处理过的同类待办再次发生时重新打开（否则没有 OPEN 待办，兜底任务不再排除该尝试，会每分钟空转重发、无告警）。
     * “成功后又失败”只登记一次：已知悉后 refund.failed 重放不应重新打开。
     */
    private boolean reopened(RefundExceptionRow e, Type type) {
        return type != Type.FAILED_AFTER_SUCCEEDED
                && mapper.reopen(e.refundNo, e.type, e.attemptNo, e.failCode, e.createdAt) == 1;
    }

    /** 渠道结果到达：关闭等待核对的超限 / 渠道已退待办（在当前事务内）。 */
    void autoResolve(String refundNo) {
        mapper.autoResolve(refundNo, s.nowUtc());
    }
}
