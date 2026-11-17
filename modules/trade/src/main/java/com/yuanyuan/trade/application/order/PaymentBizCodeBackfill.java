package com.yuanyuan.trade.application.order;

import com.yuanyuan.payment.api.PaymentBizCodeApi;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 支付单与退款单业务身份的存量回填（平台 SPI 计划 A4，变更 platform-spi #19）。
 *
 * <p>支付单只有父单号，支付又不能调用交易（交易依赖支付），所以由交易推送：按父单号游标翻页取支付侧缺身份的父单号，
 * 用 {@link OrderBizCodeQueryApi} 查父单身份（各子单身份的最近公共祖先），再调 {@link PaymentBizCodeApi#backfillBizCodes} 只写空值行。
 * 交易里查不到的父单号（非订单的支付单）跳过，游标前进，不会反复处理。幂等，可重跑。
 */
@Service
public class PaymentBizCodeBackfill {

    private static final Logger log = LoggerFactory.getLogger(PaymentBizCodeBackfill.class);

    /** 每批父单号个数：两个接口的上限取小。 */
    static final int BATCH = Math.min(PaymentBizCodeApi.MAX_BATCH, OrderBizCodeQueryApi.MAX_BATCH);

    private final PaymentBizCodeApi payments;
    private final OrderBizCodeQueryApi bizCodes;

    PaymentBizCodeBackfill(PaymentBizCodeApi payments, OrderBizCodeQueryApi bizCodes) {
        this.payments = payments;
        this.bizCodes = bizCodes;
    }

    /** 本轮结果：扫到的父单号、写入的行数（支付单 + 退款单）、交易查不到或没有身份而跳过的父单号。 */
    public record Result(int scanned, int updated, int skipped) {}

    public Result run() {
        String after = "";
        int scanned = 0;
        int updated = 0;
        int skipped = 0;
        while (true) {
            List<String> nos = payments.parentOrderNosMissingBizCode(after, BATCH);
            if (nos.isEmpty()) {
                break;
            }
            Map<String, String> found = bizCodes.bizCodesByOrderNos(nos);
            Map<String, String> writes = new LinkedHashMap<>();
            for (String no : nos) {
                String code = found.get(no);
                if (code == null || code.isBlank()) {
                    skipped++;
                } else {
                    writes.put(no, code);
                }
            }
            updated += payments.backfillBizCodes(writes);
            scanned += nos.size();
            after = nos.getLast();
            if (nos.size() < BATCH) {
                break;
            }
        }
        if (scanned > 0) {
            log.info("payment biz_code backfill: scanned={} updated={} skipped={}", scanned, updated, skipped);
        }
        return new Result(scanned, updated, skipped);
    }
}
