package com.yuanyuan.analytics.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/**
 * 服务端漏斗事件（引流页「交易漏斗分析」：关键事件从服务端发；平台 SPI 计划 K2，待定 K2-2 方案 B）。没有领域事件的步骤（进入结算、填写地址、结算错误、
 * 搜索无结果、游客加购）由 web-buyer 在接口返回后调用；只写分析模块自己的发件箱（不调外部、不抛异常），worker 再转发给分析服务。
 * 开关 {@code analytics.posthog} 关闭、事件名不在白名单、没有访客标识时不记录。
 */
public interface ServerEventApi {

    /**
     * 记录一个服务端事件。属性按白名单清洗（不在白名单的键、疑似个人信息的值丢弃）。
     *
     * @param name 事件名（{@code FunnelEvents} 里产生方为服务端的事件）
     * @param anonId 匿名访客 id（yy_aid），可空
     * @param userId 用户 id，可空；两者都空时不记录
     * @param properties 属性（值为数字、布尔或字符串）
     * @param dedupeKey 去重键（同名事件同一键只记一次，如结算会话 id + 地址 id）；为空时每次调用记一条
     * @return 是否写入了发件箱
     */
    boolean record(String name, String anonId, Long userId, Map<String, ?> properties, String dedupeKey);

    /** 登录后关联匿名访客与用户（分析服务的 {@code $identify}；接入包声明 IDENTIFY 才转发）。 */
    void identify(String anonId, long userId);

    /**
     * 提交订单时买家选的支付方式（OrderCreated 不带支付方式；转发 order_submitted 时按父单号补上，没有时为 unknown）。
     *
     * @param method card / paypal / wallet / bank / none
     */
    void notePaymentMethod(String parentOrderNo, String method);

    /** search_no_result 的 term_hash：搜索词可能含个人信息，只送哈希（去首尾空白、小写后 SHA-256 十六进制）。 */
    static String termHash(String term) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(term.strip().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
