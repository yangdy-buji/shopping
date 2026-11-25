package com.yuanyuan.web.b2b;

import com.yuanyuan.b2b.api.B2bGuardApi;
import com.yuanyuan.chat.api.ChatAiApi;
import com.yuanyuan.chat.api.ChatPresenceApi;
import com.yuanyuan.chat.api.ChatPresenceApi.BusinessHoursView;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 站点运行时配置（设计 22-B2B 贸易站 §8、§10）：站点按它隐藏没开的入口，并由它拿到 CSRF 令牌 Cookie。 */
@Tag(name = "b2b-config")
@RestController
@RequestMapping("/api/b2b/v1")
class B2bConfigController {

    static final String INQUIRY_FLAG = "b2b.inquiry";
    static final String ACCOUNT_FLAG = "b2b.account";
    static final String CHAT_FLAG = "chat.enabled";
    static final String CHAT_AI_FLAG = "chat.ai";
    static final String CONSENT_VERSION_CONFIG = "b2b.consent-version";
    static final String UPLOAD_MAX_BYTES_CONFIG = "b2b.upload.max-bytes";
    static final long UPLOAD_MAX_BYTES_DEFAULT = 10_485_760L;
    static final String UPLOAD_MAX_FILES_CONFIG = "b2b.upload.max-files";

    private final FeatureFlags flags;
    private final SysConfig config;
    private final B2bGuardApi guard;
    private final B2bVisitor visitor;
    private final ChatPresenceApi presence;
    private final ChatAiApi ai;
    private final long reachableTtlNanos;
    private final ReentrantLock refreshing = new ReentrantLock();
    private volatile Reachable reachable;

    B2bConfigController(
            FeatureFlags flags,
            SysConfig config,
            B2bGuardApi guard,
            B2bVisitor visitor,
            ChatPresenceApi presence,
            ChatAiApi ai,
            @Value("${shop.b2b.config-cache:PT5S}") Duration reachableTtl) {
        this.flags = flags;
        this.config = config;
        this.guard = guard;
        this.visitor = visitor;
        this.presence = presence;
        this.ai = ai;
        this.reachableTtlNanos = reachableTtl.toNanos();
    }

    /** 人工状态与接待时间：站点每个页面都问，读库的结果本进程留 5 秒。 */
    private record Reachable(boolean humanOnline, B2bBusinessHours hours, long readAt) {}

    private Reachable reachable() {
        Reachable r = reachable;
        if (fresh(r)) {
            return r;
        }
        if (r == null) {
            refreshing.lock();
        } else if (!refreshing.tryLock()) {
            // 有人在刷新：库慢的时候不排队，先给上一次的
            return r;
        }
        try {
            if (!fresh(reachable)) {
                reachable = new Reachable(
                        presence.humanOnline(), B2bBusinessHours.of(presence.businessHours()), System.nanoTime());
            }
            return reachable;
        } finally {
            refreshing.unlock();
        }
    }

    private boolean fresh(Reachable r) {
        return r != null && System.nanoTime() - r.readAt() < reachableTtlNanos;
    }

    /**
     * @param chatEnabled 聊天入口是否开放（开关 chat.enabled）
     * @param aiEnabled AI 现在能接待（聊天开放，且开关、预算、服务都可用；最多 30 秒前的值）
     * @param humanOnline 有真实在线坐席（聊天没开放恒为 false；最多 5 秒前的值）
     * @param businessHours 人工接待时间，只用于展示；没配置或聊天没开放为 null
     * @param turnstileSiteKey 人机验证公开站点 key；没启用为 null
     * @param signedIn 当前浏览器有有效的采购商会话（账户开关关着时恒为 false）
     * @param consentVersion 提交时带回的同意文案版本
     */
    record B2bConfigView(
            boolean inquiryEnabled,
            boolean accountEnabled,
            boolean chatEnabled,
            boolean aiEnabled,
            boolean humanOnline,
            @Schema(nullable = true) B2bBusinessHours businessHours,
            @Schema(nullable = true) String turnstileSiteKey,
            String consentVersion,
            long uploadMaxBytes,
            int uploadMaxFiles,
            boolean signedIn) {}

    /** @param day MON…SUN；open、close 为 HH:mm（按 timezone） */
    record B2bBusinessDay(String day, String open, String close) {}

    /** @param nextOpenAt 现在不在接待时间内时的下次开始时间；否则 null */
    record B2bBusinessHours(
            String timezone,
            List<B2bBusinessDay> days,
            @Schema(nullable = true) Instant nextOpenAt) {

        static B2bBusinessHours of(BusinessHoursView v) {
            return v == null
                    ? null
                    : new B2bBusinessHours(
                            v.timezone(),
                            v.days().stream()
                                    .map(d -> new B2bBusinessDay(d.day(), d.open(), d.close()))
                                    .toList(),
                            v.nextOpenAt());
        }
    }

    @Operation(summary = "站点运行时配置（不缓存；没开的入口为 false）")
    @GetMapping("/config")
    ResponseEntity<B2bConfigView> config(HttpServletRequest http) {
        boolean chat = flags.isOn(CHAT_FLAG);
        // 开关不缓存：关了立即是 false
        Reachable human = chat ? reachable() : null;
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new B2bConfigView(
                        flags.isOn(INQUIRY_FLAG),
                        flags.isOn(ACCOUNT_FLAG),
                        chat,
                        chat && ai.available(),
                        chat && human.humanOnline(),
                        chat ? human.hours() : null,
                        guard.siteKey(),
                        config.getString(CONSENT_VERSION_CONFIG, "2026-11"),
                        config.getLong(UPLOAD_MAX_BYTES_CONFIG, UPLOAD_MAX_BYTES_DEFAULT),
                        config.getInt(UPLOAD_MAX_FILES_CONFIG, 5),
                        visitor.contactId(http) != null));
    }
}
