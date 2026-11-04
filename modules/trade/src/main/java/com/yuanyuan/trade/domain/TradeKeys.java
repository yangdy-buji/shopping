package com.yuanyuan.trade.domain;

import com.yuanyuan.common.crypto.Hashes;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** 交易的稳定键与单号（专题“结算页与购物车组件化协议”§3 稳定键；订单号嵌入 user_id 基因，为分库分表准备）。 */
public final class TradeKeys {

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

    /** 父单号：P + 雪花 id + user_id 末两位。 */
    public static String parentOrderNo(long id, long userId) {
        return "P" + id + gene(userId);
    }

    /** 子单号：S + 雪花 id + user_id 末两位。 */
    public static String orderNo(long id, long userId) {
        return "S" + id + gene(userId);
    }

    private static String gene(long userId) {
        long g = Math.floorMod(userId, 100L);
        return g < 10 ? "0" + g : String.valueOf(g);
    }

    /** 服务行键 = 主行键 + ":" + 服务 offer（专题 09 §3；06 写 ":svc:"，以 09 与接口注释为准，变更 iteration-5 #122）。 */
    public static String serviceLineKey(String mainLineKey, long serviceOfferId) {
        return mainLineKey + ":" + serviceOfferId;
    }
}
