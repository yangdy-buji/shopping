package com.yuanyuan.payment.api;

import java.util.List;
import java.util.Map;

/**
 * 支付单与退款单业务身份的存量回填（平台 SPI 计划 A4，变更 platform-spi #19）。
 *
 * <p>支付单只有父单号，没有卖家与履约类型，不能按规则推算；支付又不能调用交易（交易依赖支付，会成环）。
 * 所以由交易侧一次性任务（trade.payment-biz-code-backfill）先列出缺身份的父单号，向交易查父单身份，再调本接口写入。
 * 只写空值行，幂等；不改 updated_at 与 version。
 */
public interface PaymentBizCodeApi {

    /** 单次最多处理的父单号个数（与交易 OrderBizCodeQueryApi.MAX_BATCH 一致）。 */
    int MAX_BATCH = 500;

    /**
     * 缺业务身份的父单号：支付单 biz_code 为空，或其下有 biz_code 为空的退款单。按父单号升序，游标翻页。
     *
     * @param after 游标（不含），首批传空串
     * @param limit 1–{@link #MAX_BATCH}
     */
    List<String> parentOrderNosMissingBizCode(String after, int limit);

    /**
     * 写入：父单号 → 业务身份。支付单只写 biz_code 为空的；随后该支付单下 biz_code 为空的退款单取支付单的值。
     * 空白的身份忽略。
     *
     * @return 更新的行数（支付单 + 退款单）
     */
    int backfillBizCodes(Map<String, String> parentOrderNoToBizCode);
}
