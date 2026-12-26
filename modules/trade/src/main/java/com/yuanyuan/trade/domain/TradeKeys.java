package com.yuanyuan.trade.domain;

import com.yuanyuan.common.crypto.Hashes;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** 交易的稳定键与单号（专题“结算页与购物车组件化协议”§3 稳定键）。 */
public final class TradeKeys {

    /** 单号随机段的上界（不含）：6 位数字。 */
    public static final int ORDER_NO_RANDOM_BOUND = 1_000_000;

    private static final DateTimeFormatter ORDER_DAY = DateTimeFormatter.ofPattern("yyMMdd");

    private TradeKeys() {}

    /** 排序后可选服务的哈希（16 位十六进制）；无服务为空串。 */
    public static String serviceKey(List<Long> serviceOfferIds) {
        if (serviceOfferIds == null || serviceOfferIds.isEmpty()) {
            return "";
        }
        String joined = serviceOfferIds.stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
        return Hashes.sha256Hex(joined).substring(0, 16);
    }

    /** 扩展属性按 code 排序后的哈希；无属性为空串。 */
    public static String attrKey(Map<String, String> extAttrs) {
        if (extAttrs == null || extAttrs.isEmpty()) {
            return "";
        }
        String joined = new TreeMap<>(extAttrs)
                .entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
        return Hashes.sha256Hex(joined).substring(0, 16);
    }

    /** 游客购物车行键：offerId-planId-serviceKey-attrKey。 */
    public static String guestLineKey(long offerId, Long planId, String serviceKey, String attrKey) {
        return offerId + "-" + (planId == null ? 0 : planId) + "-" + serviceKey + "-" + attrKey;
    }

    /** 立即购买行键：bn- + offerId-planId-serviceKey-attrKey。 */
    public static String buyNowLineKey(long offerId, Long planId, String serviceKey, String attrKey) {
        return "bn-" + guestLineKey(offerId, planId, serviceKey, attrKey);
    }

    /** 父单号：P + 业务日 yyMMdd + 6 位随机数字，共 13 个字符。 */
    public static String parentOrderNo(LocalDate day, int random) {
        return "P" + orderDigits(day, random);
    }

    /** 子单号：S + 业务日 yyMMdd + 6 位随机数字，共 13 个字符。 */
    public static String orderNo(LocalDate day, int random) {
        return "S" + orderDigits(day, random);
    }

    /** 数字段保持 12 位：13–19 位数字会被个人信息掩码当成卡号候选（PiiMasker、PiiGuard）。 */
    private static String orderDigits(LocalDate day, int random) {
        if (random < 0 || random >= ORDER_NO_RANDOM_BOUND) {
            throw new IllegalArgumentException("order number random part out of range: " + random);
        }
        return ORDER_DAY.format(day) + "%06d".formatted(random);
    }

    /** 服务行键 = 主行键 + ":" + 服务 offer（专题 09 §3；06 写 ":svc:"，以 09 与接口注释为准，变更 iteration-5 #122）。 */
    public static String serviceLineKey(String mainLineKey, long serviceOfferId) {
        return mainLineKey + ":" + serviceOfferId;
    }
}
