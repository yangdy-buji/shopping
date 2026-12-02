package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.spi.BizContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 引流接入动作网关（平台 SPI 计划 AGW，接 G2 #714、G3 #749、G4 #762）：帖子提交审核、重新排期、发布失败的重试建议都经
 * {@link ActionGatewayApi#submit}（业务身份 {@code self.vsmall.2c}）；业务页面上的「审核通过」「重新排期」就是批准对应的收件箱条目。
 * 幂等键 = {@code <动作>:<对象>:<输入摘要>}，输入里带「这一轮」的时间（提交审核时间、暂停时间、失败时间），驳回后重新提交是新的一次。
 */
@Component
public class GrowthGateway {

    /** 本站点的自营身份（变更 cn-#3）。 */
    public static BizContext biz() {
        return BizContext.of(SiteIdentity.self());
    }

    public static final String POST_PUBLISH = "post.publish";
    public static final String POST_RESUME = "post.resume";
    public static final String VARIANT_RETRY = "post.variant.retry";
    /** 规则触发（恢复可售、发布失败）的来源。 */
    public static final String SYSTEM = "ROLE:system";

    // 延迟取：避免动作（ActionCatalog 收集的 bean）与网关之间成环
    private final ObjectProvider<ActionGatewayApi> gateway;
    private final ObjectProvider<InboxApi> inbox;
    private final JsonMapper json = JsonMapper.builder().build();

    GrowthGateway(ObjectProvider<ActionGatewayApi> gateway, ObjectProvider<InboxApi> inbox) {
        this.gateway = gateway;
        this.inbox = inbox;
    }

    public boolean enabled() {
        return gateway.getObject().enabled();
    }

    /** @param source {@code USER:<员工 id>} 或 {@link #SYSTEM} */
    public ActionSubmitResult submit(String actionCode, String target, Object input, String source) {
        String inputJson = json.writeValueAsString(input);
        String key = actionCode + ":" + target + ":" + digest(inputJson);
        ActionSubmitResult r = send(actionCode, inputJson, source, key);
        if (r.duplicate()
                && source.startsWith("USER:")
                && !"PENDING".equals(r.status())
                && !"SHADOWED".equals(r.status())) {
            // 人重新提交（同一轮上一次已在收件箱被驳回或已生效）是新的一次；规则触发的重复事件仍按幂等只记一次
            r = send(actionCode, inputJson, source, key + ":" + System.currentTimeMillis());
        }
        return r;
    }

    private ActionSubmitResult send(String actionCode, String inputJson, String source, String key) {
        return gateway.getObject()
                .submit(new ActionRequest(actionCode, biz(), inputJson, source, null, null, key, false));
    }

    public Optional<InboxItemView> pending(String actionCode, String target) {
        return inbox.getObject().pending(actionCode, target).stream().findFirst();
    }

    public InboxApi inbox() {
        return inbox.getObject();
    }

    public static String post(long postId) {
        return "post:" + postId;
    }

    public static String variant(long variantId) {
        return "variant:" + variantId;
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
