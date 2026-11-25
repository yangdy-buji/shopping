package com.yuanyuan.chat.application;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** 聊天的开关与参数（feature_flag {@code chat.*}，sys_config {@code chat.*}；V202612229460、V202612229481）。 */
@Component
class ChatSettings {

    static final String ENABLED_FLAG = "chat.enabled";

    /** 登录过而没有商机的会话的留存月数（归 b2b 的参数，与商机同值）。 */
    private static final String RETENTION_MONTHS_PARAM = "b2b.retention-months";

    /** 发给采购商的邮件的回信地址（归 b2b 的参数，V202612229465）。 */
    private static final String REPLY_TO_PARAM = "b2b.reply-to";

    static final String REPLY_TO_DEFAULT = "partners@voyageseekllc.com";

    private final FeatureFlags flags;
    private final SysConfig config;

    ChatSettings(FeatureFlags flags, SysConfig config) {
        this.flags = flags;
        this.config = config;
    }

    boolean enabled() {
        return flags.isOn(ENABLED_FLAG);
    }

    Duration waitForAgent() {
        return seconds(config.getInt("chat.route.wait-seconds", 60));
    }

    Duration agentIdle() {
        return seconds(config.getInt("chat.route.agent-idle-seconds", 300));
    }

    Duration autoHold() {
        return minutes(config.getInt("chat.route.auto-hold-minutes", 10));
    }

    int agentCapacity() {
        return Math.max(1, config.getInt("chat.agent.capacity", 5));
    }

    Duration heartbeatTimeout() {
        return seconds(config.getInt("chat.agent.heartbeat-seconds", 90));
    }

    Duration idleClose() {
        return minutes(config.getInt("chat.session.idle-minutes", 30));
    }

    Duration reopenWindow() {
        return Duration.ofDays(Math.max(0, config.getInt("chat.session.reopen-days", 7)));
    }

    int cardRounds() {
        return Math.max(1, config.getInt("chat.contact-card.rounds", 5));
    }

    Duration pendingMailGap() {
        return minutes(config.getInt("chat.mail.pending-minutes", 10));
    }

    Duration offlineAfter() {
        return minutes(config.getInt("chat.mail.offline-minutes", 5));
    }

    Duration offlineMailGap() {
        return minutes(config.getInt("chat.mail.offline-dedup-minutes", 30));
    }

    Duration anonymousRetention() {
        return Duration.ofDays(Math.max(1, config.getInt("chat.retention-days-anonymous", 90)));
    }

    int retentionMonths() {
        return Math.max(1, config.getInt(RETENTION_MONTHS_PARAM, 24));
    }

    String replyTo() {
        return config.getString(REPLY_TO_PARAM, REPLY_TO_DEFAULT);
    }

    private static Duration seconds(int n) {
        return Duration.ofSeconds(Math.max(1, n));
    }

    private static Duration minutes(int n) {
        return Duration.ofMinutes(Math.max(1, n));
    }
}
