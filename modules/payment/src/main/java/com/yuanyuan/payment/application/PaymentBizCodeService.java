package com.yuanyuan.payment.application;

import com.yuanyuan.payment.api.PaymentBizCodeApi;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 支付单与退款单业务身份的存量回填（平台 SPI 计划 A4，变更 platform-spi #19）。调用方：交易 PaymentBizCodeBackfill。
 * 每个父单一个独立短事务（支付单与其退款单一起），不影响进行中的状态迁移（不改 version）。
 */
@Service
class PaymentBizCodeService implements PaymentBizCodeApi {

    private final PaySupport s;
    private final PayOrderMapper orders;

    PaymentBizCodeService(PaySupport s, PayOrderMapper orders) {
        this.s = s;
        this.orders = orders;
    }

    @Override
    public List<String> parentOrderNosMissingBizCode(String after, int limit) {
        int n = Math.clamp(limit, 1, MAX_BATCH);
        return orders.parentOrderNosMissingBizCode(after == null ? "" : after, n);
    }

    @Override
    public int backfillBizCodes(Map<String, String> parentOrderNoToBizCode) {
        if (parentOrderNoToBizCode == null || parentOrderNoToBizCode.isEmpty()) {
            return 0;
        }
        if (parentOrderNoToBizCode.size() > MAX_BATCH) {
            throw new IllegalArgumentException("at most " + MAX_BATCH + " parent orders per call");
        }
        int updated = 0;
        for (Map.Entry<String, String> e : parentOrderNoToBizCode.entrySet()) {
            String parent = e.getKey();
            String code = e.getValue();
            if (parent == null || parent.isBlank() || code == null || code.isBlank()) {
                continue;
            }
            updated += s.tx(st -> orders.fillBizCode(parent, code) + orders.fillRefundBizCodes(parent));
        }
        return updated;
    }
}
