package com.yuanyuan.chat.application;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Component;

/** 聊天的开关与参数（feature_flag {@code chat.*}，sys_config {@code chat.*}；V202612229460、V202612229481、V202612229502、V202612229503）。 */
@Component
class ChatSettings {

    static final String ENABLED_FLAG = "chat.enabled";
    static final String AI_FLAG = "chat.ai";
    static final String TRANSLATE_FLAG = "chat.translate";

    /** agent 的总开关：打开后 AI 一律只建议，聊天的 AI 回答与总结也停。 */
    static final String SUGGEST_ONLY_FLAG = "agent.suggest-only";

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

    /** AI 接待与总结的开关：chat.ai 开着，且没有打开 agent.suggest-only。 */
    boolean aiOn() {
        return flags.isOn(AI_FLAG) && !flags.isOn(SUGGEST_ONLY_FLAG);
    }

    /**
     * 这之前的聊天文字不给 AI（总结、历史）：chat.ai 最近一次打开、agent.suggest-only 最近一次关闭，取晚的。chat.ai 的取不到按现在，
     * 一条都不给；没有 suggest-only 这一行就是从没开过。
     */
    LocalDateTime aiSince(LocalDateTime now) {
        return flags.enabledSince(AI_FLAG)
                .map(on -> flags.changedAt(SUGGEST_ONLY_FLAG)
                        .filter(off -> off.isAfter(on))
                        .orElse(on))
                .map(t -> LocalDateTime.ofInstant(t, ZoneOffset.UTC))
                .orElse(now);
    }

    boolean translateOn() {
        return flags.isOn(TRANSLATE_FLAG);
    }

    Duration aiQuiet() {
        return Duration.ofMillis(Math.clamp(config.getInt("chat.ai.quiet-millis", 800), 0, 10_000));
    }

    /** 一轮的总时限：最多 20 秒（设计 §7.1），调不大。 */
    Duration aiTimeout() {
        return Duration.ofSeconds(Math.clamp(config.getInt("chat.ai.timeout-seconds", 20), 1, 20));
    }

    int aiSessionTurns() {
        return Math.max(0, config.getInt("chat.ai.session-turns", 40));
    }

    int aiVisitorDaily() {
        return Math.max(0, config.getInt("chat.ai.visitor-daily", 100));
    }

    /** 同一来源 IP 每个 UTC 日的 AI 轮数上限；0 = 不限（与 visitor-daily 不同，它的 0 是一轮都不给）。 */
    int aiIpDaily() {
        return Math.max(0, config.getInt("chat.ai.ip-daily", 200));
    }

    /** AI 回答里不得出现的词（内置词表之外），换行分隔。 */
    List<String> aiBlockedTerms() {
        return config.getString("chat.ai.blocked-terms", "")
                .lines()
                .map(String::strip)
                .filter(t -> !t.isEmpty())
                .toList();
    }

    int translateRecent() {
        return Math.clamp(config.getInt("chat.translate.recent", 30), 1, 100);
    }

    Duration translateTimeout() {
        return Duration.ofSeconds(Math.clamp(config.getInt("chat.translate.timeout-seconds", 8), 1, 60));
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
