package com.yuanyuan.agent.application.tools;

import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 工单关联订单的收件人原文（姓名及其各词、电话、邮箱、街道、城市、完整邮编），只用于把工单自由文本里出现的这些值换成 ***——
 * 文本里的人名靠规则识别不了，已知的才能替换。原文只在本次调用栈里，不进输出、不写日志。
 */
final class KnownBuyerPii {

    private static final Logger log = LoggerFactory.getLogger(KnownBuyerPii.class);

    private KnownBuyerPii() {}

    static List<String> of(OpsOrderApi orders, String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return List.of();
        }
        ReceiverSnapshot r;
        try {
            r = orders.detail(orderNo).receiver();
        } catch (RuntimeException e) {
            log.debug(
                    "linked order not readable for masking, cause={}",
                    e.getClass().getSimpleName());
            return List.of();
        }
        if (r == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        if (r.name() != null) {
            out.add(r.name());
            for (String part : r.name().strip().split("\\s+")) {
                out.add(part);
            }
        }
        out.add(r.phone());
        out.add(r.email());
        out.add(r.line1());
        out.add(r.line2());
        out.add(r.city());
        out.add(r.zip());
        return out;
    }
}
