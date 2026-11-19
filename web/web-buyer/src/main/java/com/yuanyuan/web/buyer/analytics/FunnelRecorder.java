package com.yuanyuan.web.buyer.analytics;

import com.yuanyuan.analytics.api.ServerEventApi;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * web-buyer 记服务端漏斗事件的薄封装（平台 SPI 计划 K2 待定 K2-2 方案 B）：从请求取匿名访客 id（yy_aid）与登录买家，调用分析模块的
 * {@link ServerEventApi}（只写发件箱）。任何失败都吞掉并告警——分析不得影响结算、下单与搜索，也不得掩盖原来的业务异常。
 */
@Component
public class FunnelRecorder {

    private static final Logger log = LoggerFactory.getLogger(FunnelRecorder.class);

    private final ServerEventApi events;

    FunnelRecorder(ServerEventApi events) {
        this.events = events;
    }

    /** 记一个事件（访客取请求里的 yy_aid 与登录买家）。 */
    public void record(HttpServletRequest http, String name, Map<String, ?> properties, String dedupeKey) {
        try {
            events.record(name, AnonymousVisitor.of(http), buyerId(http), properties, dedupeKey);
        } catch (RuntimeException e) {
            log.warn("funnel event {} not recorded: {}", name, e.getClass().getSimpleName());
        }
    }

    /** 提交订单时买家选的支付方式（转发 order_submitted 时补上）。 */
    public void paymentMethod(String parentOrderNo, String method) {
        try {
            events.notePaymentMethod(parentOrderNo, method);
        } catch (RuntimeException e) {
            log.warn("payment method hint not recorded: {}", e.getClass().getSimpleName());
        }
    }

    /** 登录成功：关联该浏览器的匿名访客 id 与用户。 */
    public void identify(HttpServletRequest http, long userId) {
        String anonId = AnonymousVisitor.of(http);
        if (anonId == null) {
            return;
        }
        try {
            events.identify(anonId, userId);
        } catch (RuntimeException e) {
            log.warn("analytics identify failed: {}", e.getClass().getSimpleName());
        }
    }

    static Long buyerId(HttpServletRequest http) {
        try {
            return Auth.current(http)
                    .filter(SessionPrincipal::isBuyer)
                    .map(SessionPrincipal::accountId)
                    .orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
