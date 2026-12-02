package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionPolicyAdminApi;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.application.sources.PlatformContexts;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 选品接入动作网关（平台 SPI 计划 AGW，设计变更 platform-spi #536 起）：人在后台点「通过并上架」「采纳下架」等按钮时，把动作经
 * {@link ActionGatewayApi#submit} 提交（来源 {@code USER:<员工 id>}，业务身份 {@code self.vsmall.2c}），按策略级别处理；开关 {@code agent.gateway}
 * 关闭时按钮置灰、提交抛 AGT_GATEWAY_DISABLED，不绕过网关。另给护栏读生效限额（L1 时网关不计数，护栏在动作的 {@code validate} 里自查）。
 */
@Component
public class GatewayLink {

    private static final Logger log = LoggerFactory.getLogger(GatewayLink.class);

    // 延迟取：动作（ActionCatalog 收集的 bean）间接依赖本类，本类又要用网关，直接注入会成环
    private final ObjectProvider<ActionGatewayApi> gatewayProvider;
    private final ObjectProvider<InboxApi> inboxProvider;
    private final ObjectProvider<ActionPolicyAdminApi> policiesProvider;
    private final JsonMapper json = JsonMapper.builder().build();

    GatewayLink(
            ObjectProvider<ActionGatewayApi> gateway,
            ObjectProvider<InboxApi> inbox,
            ObjectProvider<ActionPolicyAdminApi> policies) {
        this.gatewayProvider = gateway;
        this.inboxProvider = inbox;
        this.policiesProvider = policies;
    }

    public boolean enabled() {
        return gatewayProvider.getObject().enabled();
    }

    /**
     * 人在后台发起的提交。幂等键 = {@code <动作>:<业务对象>:<输入摘要>}：同一内容重复点只提交一次，内容改了（或上次已被驳回后重新提交）是新的一次。
     */
    public ActionSubmitResult submit(String actionCode, String object, Object input, long operatorId) {
        String inputJson = json.writeValueAsString(input);
        String key = actionCode + ":" + object + ":" + digest(inputJson);
        ActionSubmitResult r = send(actionCode, inputJson, operatorId, key);
        if (r.duplicate() && !STILL_OPEN.contains(r.status())) {
            // 同样内容上一次已被驳回或已生效（如上架后终止再重上）：是新的一次提交，不拿回旧结果
            r = send(actionCode, inputJson, operatorId, key + ":" + System.currentTimeMillis());
        }
        return r;
    }

    /** 重复提交时仍算「同一次」的状态（还在收件箱里）。 */
    static final java.util.Set<String> STILL_OPEN = java.util.Set.of("PENDING", "SHADOWED");

    private ActionSubmitResult send(String actionCode, String inputJson, long operatorId, String key) {
        return gatewayProvider
                .getObject()
                .submit(new ActionRequest(
                        actionCode, PlatformContexts.biz(), inputJson, "USER:" + operatorId, null, null, key, false));
    }

    /** 某对象上待批准的收件箱条目（最新一条）。 */
    public Optional<InboxItemView> pending(String actionCode, String target) {
        try {
            return inboxProvider.getObject().pending(actionCode, target).stream()
                    .findFirst();
        } catch (RuntimeException e) {
            log.warn(
                    "pending inbox lookup failed action={} error={}",
                    actionCode,
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** 某对象上全部待批准的条目（新的在前）。 */
    public java.util.List<InboxItemView> pendingAll(String actionCode, String target) {
        try {
            return inboxProvider.getObject().pending(actionCode, target);
        } catch (RuntimeException e) {
            log.warn(
                    "pending inbox lookup failed action={} error={}",
                    actionCode,
                    e.getClass().getSimpleName());
            return java.util.List.of();
        }
    }

    /** 批准收件箱条目（业务页面上的「批准」与收件箱同一条路径：再校验、执行、记录）。 */
    public InboxItemView approve(long itemId, long operatorId) {
        return inboxProvider.getObject().approve(itemId, operatorId);
    }

    /**
     * 动作在 {@code self.vsmall.2c} 上的生效限额；没有配置或该键缺省时取 {@code def}（护栏不因策略缺省而放开）。
     */
    public int limit(String actionCode, String key, int def) {
        Map<String, BigDecimal> limits;
        try {
            limits = policiesProvider
                    .getObject()
                    .effectiveLimits(
                            actionCode, PlatformContexts.biz().identity().code());
        } catch (BizException e) {
            return def;
        }
        BigDecimal v = limits == null ? null : limits.get(key);
        return v == null ? def : Math.max(0, v.intValue());
    }

    static String digest(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
