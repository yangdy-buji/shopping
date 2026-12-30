package com.yuanyuan.fulfillment.api;

import java.util.Optional;

/**
 * 面单自动打印队列（用户 2026-12-30，变更 cn-#165）：连着面单机的电脑上的打印助手逐张领取、打印、回报。
 * 只排 24 小时内打单、待出库、没打印过的发货面单；人工在发货中心打印过的不再排。
 */
public interface LabelPrintApi {

    /** 打印助手 API Key 的 scope（与 OpenApiKeyApi.SCOPES 登记的一致）。 */
    String SCOPE = "label:print";

    /** 领取最早一张；没有时为空。领取后 5 分钟没回报可被重新领取，同一张最多领取 3 次。 */
    Optional<PrintJob> claimNext(long sellerId);

    /** 已领取且还没出库的面单 PDF；不是（包括已作废）抛 FUL_PACKAGE_NOT_FOUND。 */
    byte[] label(long sellerId, String packageNo);

    /** 已打印（幂等）。 */
    void printed(long sellerId, String packageNo);

    /** 打印失败：立即可以重新领取，次数用完后只能人工打印。 */
    void failed(long sellerId, String packageNo);

    record PrintJob(String packageNo, String deliveryNo) {}
}
