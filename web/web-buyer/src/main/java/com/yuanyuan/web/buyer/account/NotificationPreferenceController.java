package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.notification.api.NotificationError;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.PreferenceKey;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知偏好中心与邮件退订（买家端 #19；通知与统计 §4；迭代 6 切片 6B，变更 iteration-5 #152、#156）。
 * <ul>
 *   <li>偏好中心须登录，只读写本人；</li>
 *   <li>退订免登录，凭签名令牌：GET 只说明退订项（邮件安全扫描器会预取链接，不能改状态），POST 执行。POST 同时是 List-Unsubscribe-Post 的目标
 *       （RFC 8058：邮箱服务商发 {@code List-Unsubscribe=One-Click} 表单，不带 Cookie，所以路径免 CSRF，见 CsrfFilter；正文不读）。幂等。</li>
 * </ul>
 */
@Tag(name = "buyer-notification-preferences")
@RestController
@RequestMapping("/api/buyer/v1")
class NotificationPreferenceController {

    private final NotificationPreferenceApi preferences;

    NotificationPreferenceController(NotificationPreferenceApi preferences) {
        this.preferences = preferences;
    }

    record NotificationPreferenceItem(
            String key, String channel, boolean optedIn, boolean available, Instant updatedAt) {}

    record NotificationPreferenceList(List<NotificationPreferenceItem> items) {}

    record UpdateNotificationPreferenceRequest(Boolean optedIn) {}

    /** @param topic 退订项：MARKETING_EMAIL / REVIEW_INVITATION_EMAIL */
    record UnsubscribeStatus(String topic) {}

    @Operation(operationId = "listNotificationPreferences", summary = "通知偏好中心：全部偏好项")
    @BuyerOnly
    @GetMapping("/account/notification-preferences")
    ResponseEntity<NotificationPreferenceList> list(HttpServletRequest http) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(view(Auth.buyer(http).accountId()));
    }

    @Operation(operationId = "updateNotificationPreference", summary = "修改一项通知偏好（短信项暂时只能关闭）")
    @BuyerOnly
    @PutMapping("/account/notification-preferences/{key}")
    NotificationPreferenceList update(
            @PathVariable String key, @RequestBody UpdateNotificationPreferenceRequest req, HttpServletRequest http) {
        if (req == null || req.optedIn() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        long userId = Auth.buyer(http).accountId();
        preferences.update(userId, parse(key), req.optedIn(), evidence(http));
        return view(userId);
    }

    @Operation(operationId = "describeUnsubscribe", summary = "退订落地页：令牌对应的退订项（不改变状态）")
    @GetMapping("/notifications/unsubscribe")
    ResponseEntity<UnsubscribeStatus> describe(@RequestParam String token) {
        PreferenceKey topic =
                preferences.unsubscribeTopic(token).orElseThrow(NotificationPreferenceController::invalidLink);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new UnsubscribeStatus(topic.name()));
    }

    @Operation(operationId = "unsubscribeOneClick", summary = "一键退订（RFC 8058，签名令牌，免登录，幂等）")
    @PostMapping("/notifications/unsubscribe")
    UnsubscribeStatus unsubscribe(@RequestParam String token, HttpServletRequest http) {
        PreferenceKey topic = preferences
                .unsubscribe(token, evidence(http))
                .orElseThrow(NotificationPreferenceController::invalidLink);
        return new UnsubscribeStatus(topic.name());
    }

    private NotificationPreferenceList view(long userId) {
        return new NotificationPreferenceList(preferences.list(userId).stream()
                .map(p -> new NotificationPreferenceItem(
                        p.key().name(), p.key().channel(), p.optedIn(), p.available(), p.updatedAt()))
                .toList());
    }

    private static PreferenceKey parse(String key) {
        try {
            return PreferenceKey.valueOf(key);
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private static BizException invalidLink() {
        return new BizException(NotificationError.NOTIFY_UNSUBSCRIBE_LINK_INVALID);
    }

    private static NotificationPreferenceApi.Evidence evidence(HttpServletRequest http) {
        return new NotificationPreferenceApi.Evidence(http.getRemoteAddr(), http.getHeader("User-Agent"));
    }
}
