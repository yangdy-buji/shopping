package com.yuanyuan.notification.application;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.notification.api.AbandonedCartSource;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.SendLogMapper;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 弃购邮件（通知与统计 §2.1；迭代 6 切片 6B，变更 iteration-5 #158–#161）。默认关闭（sys_config notification.abandoned-cart.enabled，检查表 D8）。
 * <ul>
 *   <li>对象：登录买家、营销邮件已同意；购物车最近更新时间在 4–28 小时之间（可调），此后无新订单（交易模块判定，见 {@link AbandonedCartSource}）；</li>
 *   <li>频控：同一买家 7 天内最多 1 封；发送前再确认同意、抑制名单、购物车仍有可购买的商品；任一不满足跳过，不写日志、不占额度；</li>
 *   <li>内容：模板 ABANDONED_CART，最多 3 个仍可购买的商品标题（失效、无货的不列；全部失效不发）与回到购物车的 UTM 链接；
 *       不写价格（邮件打开时价格可能已变，以购物车页为准）、不发券、不显示限时折扣。页脚与退订头由 {@link SendPolicy} 统一追加；</li>
 *   <li>幂等键 ABANDONED_CART:{userId}:{购物车更新毫秒}：同一次更新只发一次。</li>
 * </ul>
 */
@Service
class AbandonedCartService {

    static final String TEMPLATE = "ABANDONED_CART";
    static final int MAX_ITEMS = 3;
    private static final int PAGE = 200;

    private static final Logger log = LoggerFactory.getLogger(AbandonedCartService.class);

    private final AbandonedCartSource carts;
    private final NotificationPreferenceApi preferences;
    private final RecipientResolver recipients;
    private final SuppressionMapper suppression;
    private final SendLogMapper sendLogs;
    private final NotificationSendApi sender;
    private final ObjectProvider<SysConfig> config;
    private final Clock clock;
    private final String buyerBaseUrl;

    AbandonedCartService(
            AbandonedCartSource carts,
            NotificationPreferenceApi preferences,
            RecipientResolver recipients,
            SuppressionMapper suppression,
            SendLogMapper sendLogs,
            NotificationSendApi sender,
            ObjectProvider<SysConfig> config,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.carts = carts;
        this.preferences = preferences;
        this.recipients = recipients;
        this.suppression = suppression;
        this.sendLogs = sendLogs;
        this.sender = sender;
        this.config = config;
        this.clock = clock;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    /** 返回本轮发出的封数。开关关闭返回 0。单个买家失败只记日志，不影响其他买家。 */
    int run() {
        SysConfig c = config.getIfAvailable();
        if (c == null || !c.getBoolean("notification.abandoned-cart.enabled", false)) {
            return 0;
        }
        Instant now = clock.instant();
        Instant from = now.minus(c.getDuration("notification.abandoned-cart.max-age", Duration.ofHours(28)));
        Instant to = now.minus(c.getDuration("notification.abandoned-cart.min-age", Duration.ofHours(4)));
        Duration window = c.getDuration("notification.abandoned-cart.frequency", Duration.ofDays(7));
        int cap = c.getInt("notification.abandoned-cart.max-per-run", 1000);
        int sent = 0;
        long after = 0;
        while (sent < cap) {
            List<AbandonedCartSource.Candidate> page = carts.candidates(from, to, after, PAGE);
            for (AbandonedCartSource.Candidate candidate : page) {
                JobRound.item();
                after = candidate.userId();
                if (sent >= cap) {
                    break;
                }
                try {
                    if (sendOne(candidate, now, window)) {
                        sent++;
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn(
                            "abandoned cart mail skipped: userId={}, cause={}",
                            candidate.userId(),
                            e.getClass().getSimpleName());
                }
            }
            if (page.size() < PAGE) {
                break;
            }
        }
        return sent;
    }

    private boolean sendOne(AbandonedCartSource.Candidate candidate, Instant now, Duration window) {
        long userId = candidate.userId();
        if (!preferences.isOptedIn(userId, PreferenceKey.MARKETING_EMAIL)) {
            return false;
        }
        LocalDateTime since = LocalDateTime.ofInstant(now.minus(window), ZoneOffset.UTC);
        if (sendLogs.countSince(PreferenceService.BUYER, userId, TEMPLATE, since) > 0) {
            return false;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(userId);
        if (to.isEmpty() || to.get().email() == null) {
            return false;
        }
        String hash = NotificationSendService.addressHash(
                MessageChannel.EMAIL, to.get().email());
        if (suppression.countAnyScope(MessageChannel.EMAIL.name(), hash) > 0) {
            return false;
        }
        Optional<AbandonedCartSource.Digest> digest = carts.digest(userId, candidate.lastUpdatedAt(), MAX_ITEMS);
        if (digest.isEmpty() || digest.get().titles().isEmpty()) {
            return false;
        }
        NotificationSendApi.SendResult result = sender.sendNow(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + userId + ":" + candidate.lastUpdatedAt().toEpochMilli(),
                TEMPLATE,
                MessageChannel.EMAIL.name(),
                PreferenceService.BUYER,
                userId,
                to.get().email(),
                variables(digest.get(), buyerBaseUrl)));
        return NotificationSendService.SENT.equals(result.status());
    }

    static Map<String, String> variables(AbandonedCartSource.Digest digest, String baseUrl) {
        Map<String, String> v = new HashMap<>();
        v.put("items", digest.titles().stream().map(t -> "- " + t).collect(Collectors.joining("\n")));
        v.put("moreItems", digest.moreCount() > 0 ? "\n...and " + digest.moreCount() + " more" : "");
        v.put("cartUrl", baseUrl + "/cart?utm_source=email&utm_medium=email&utm_campaign=abandoned_cart");
        return v;
    }
}
