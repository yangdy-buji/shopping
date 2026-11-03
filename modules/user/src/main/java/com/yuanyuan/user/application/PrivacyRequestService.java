package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.ConsentApi;
import com.yuanyuan.user.api.ConsentApi.RecordConsentCommand;
import com.yuanyuan.user.api.ConsentPurpose;
import com.yuanyuan.user.api.ConsentSource;
import com.yuanyuan.user.api.ConsentStatus;
import com.yuanyuan.user.api.PrivacyRequestApi;
import com.yuanyuan.user.api.PrivacyRequestStatus;
import com.yuanyuan.user.api.PrivacyRequestType;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.PrivacyRules;
import com.yuanyuan.user.infrastructure.PrivacyRequestMapper;
import com.yuanyuan.user.infrastructure.PrivacyRequestRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 隐私权利请求最小实现（设计变更 iteration-4 #84）：
 * <ul>
 *   <li>访问 / 删除 / 更正 / 导出须登录：登录本身经邮箱验证码，按设计“登录态提交的自动验证”记 VERIFIED、进入 IN_PROGRESS，
 *       由运营在 45 天内人工处理（派发与各模块回执随后续迭代）；</li>
 *   <li>退出出售 / 共享无需验证：立即写 consent（SALE_SHARING、ADVERTISING = DENIED；带 Sec-GPC 时来源记 GPC）并完成；
 *       游客按浏览器访客 id 记录，不收集邮箱；</li>
 *   <li>登录买家发受理回执（账号邮箱，sendNow）；游客不发（不按未验证的输入地址发信）。</li>
 * </ul>
 */
@Service
class PrivacyRequestService implements PrivacyRequestApi {

    private static final Logger log = LoggerFactory.getLogger(PrivacyRequestService.class);
    /** 隐私选择页退出表单的文案版本（consent_record.text_version）。 */
    static final String OPT_OUT_TEXT_VERSION = "privacy-choices-v1";

    private final PrivacyRequestMapper requests;
    private final UserMapper users;
    private final ConsentApi consents;
    private final NotificationSendApi notifications;
    private final IdGenerator ids;
    private final Clock clock;
    private final String buyerBaseUrl;

    PrivacyRequestService(
            PrivacyRequestMapper requests,
            UserMapper users,
            ConsentApi consents,
            NotificationSendApi notifications,
            IdGenerator ids,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.requests = requests;
        this.users = users;
        this.consents = consents;
        this.notifications = notifications;
        this.ids = ids;
        this.clock = clock;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    @Override
    @Transactional
    public SubmitResult submit(SubmitPrivacyRequestCommand c) {
        if (c.type() == null
                || c.requestId() == null
                || c.requestId().isBlank()
                || c.requestId().length() > 64) {
            throw new BizException(UserError.USER_PRIVACY_REQUEST_INVALID);
        }
        if (c.userId() == null && PrivacyRules.requiresSignIn(c.type())) {
            throw new BizException(UserError.USER_PRIVACY_SIGN_IN_REQUIRED);
        }
        String visitorId = PrivacyRules.validVisitorId(c.visitorId()) ? c.visitorId() : null;
        if (c.userId() == null && visitorId == null) {
            throw new BizException(
                    UserError.USER_PRIVACY_REQUEST_INVALID,
                    MessageText.variant(UserError.USER_PRIVACY_REQUEST_INVALID, "visitorIdRequired"));
        }
        UserRow user = c.userId() == null ? null : users.selectById(c.userId());
        if (c.userId() != null && user == null) {
            throw new BizException(UserError.USER_PRIVACY_SIGN_IN_REQUIRED);
        }

        Instant received = clock.instant();
        LocalDateTime now = LocalDateTime.ofInstant(received, ZoneOffset.UTC);
        boolean optOut = c.type() == PrivacyRequestType.OPT_OUT_SALE;
        if (optOut) {
            // 同一主体重复退出（变更 iteration-4 #303）：不再每次新建一行，重新写一次同意（状态不变时不追加证据）后返回已有请求
            PrivacyRequestRow done = completedOptOut(c.userId(), visitorId);
            if (done != null) {
                applyOptOut(c, visitorId);
                return result(done);
            }
        }
        long id = ids.nextId();
        PrivacyRequestRow row = new PrivacyRequestRow();
        row.id = id;
        row.requestNo = "PR-" + id;
        row.requestId = c.requestId();
        row.type = c.type().name();
        row.subjectUserId = c.userId();
        row.subjectEmailHash = user == null || user.email == null ? null : Hashes.emailHash(user.email);
        row.subjectVisitorId = visitorId;
        row.jurisdiction = PrivacyRules.jurisdiction(c.jurisdiction());
        row.channel = c.userId() == null ? "WEB" : "ACCOUNT";
        row.verificationStatus = optOut ? "NOT_REQUIRED" : "VERIFIED";
        row.status = (optOut ? PrivacyRequestStatus.COMPLETED : PrivacyRequestStatus.IN_PROGRESS).name();
        row.receivedAt = now;
        row.dueAt = LocalDateTime.ofInstant(PrivacyRules.dueAt(received), ZoneOffset.UTC);
        row.completedAt = optOut ? now : null;
        row.createdAt = now;
        row.updatedAt = now;

        if (requests.insertIgnore(row) == 0) {
            PrivacyRequestRow existing = byRequestId(c.requestId());
            if (existing == null
                    || !Objects.equals(existing.subjectUserId, c.userId())
                    || !existing.type.equals(row.type)) {
                throw new BizException(
                        UserError.USER_PRIVACY_REQUEST_INVALID,
                        MessageText.variant(UserError.USER_PRIVACY_REQUEST_INVALID, "requestIdReused"));
            }
            return result(existing);
        }

        if (optOut) {
            applyOptOut(c, visitorId);
        }
        if (user != null && user.email != null) {
            sendReceipt(row, c.type(), user);
        }
        return result(row);
    }

    @Override
    public List<PrivacyRequestView> listMine(long userId) {
        return requests
                .selectList(new QueryWrapper<PrivacyRequestRow>()
                        .eq("subject_user_id", userId)
                        .orderByDesc("received_at")
                        .last("LIMIT 50"))
                .stream()
                .map(r -> new PrivacyRequestView(
                        r.requestNo,
                        PrivacyRequestType.valueOf(r.type),
                        r.verificationStatus,
                        PrivacyRequestStatus.valueOf(r.status),
                        instant(r.receivedAt),
                        instant(r.dueAt),
                        instant(r.completedAt)))
                .toList();
    }

    private void applyOptOut(SubmitPrivacyRequestCommand c, String visitorId) {
        ConsentSource source = c.gpc() ? ConsentSource.GPC : ConsentSource.FORM;
        if (c.userId() != null) {
            optOut(ConsentApi.SUBJECT_USER, String.valueOf(c.userId()), source, c);
        }
        if (visitorId != null) {
            optOut(ConsentApi.SUBJECT_VISITOR, visitorId, source, c);
        }
    }

    /** 已完成的退出请求：登录买家按账号，游客按访客 id。 */
    private PrivacyRequestRow completedOptOut(Long userId, String visitorId) {
        QueryWrapper<PrivacyRequestRow> q = new QueryWrapper<PrivacyRequestRow>()
                .eq("`type`", PrivacyRequestType.OPT_OUT_SALE.name())
                .eq("status", PrivacyRequestStatus.COMPLETED.name());
        if (userId != null) {
            q.eq("subject_user_id", userId);
        } else {
            q.isNull("subject_user_id").eq("subject_visitor_id", visitorId);
        }
        return requests.selectOne(q.orderByDesc("received_at").last("LIMIT 1"));
    }

    private void optOut(String subjectType, String subjectId, ConsentSource source, SubmitPrivacyRequestCommand c) {
        for (ConsentPurpose p : List.of(ConsentPurpose.SALE_SHARING, ConsentPurpose.ADVERTISING)) {
            consents.record(new RecordConsentCommand(
                    c.requestId(),
                    subjectType,
                    subjectId,
                    p,
                    ConsentStatus.DENIED,
                    source,
                    OPT_OUT_TEXT_VERSION,
                    c.ip(),
                    c.userAgent()));
        }
    }

    /** 回执失败不影响受理（请求已登记，买家可在隐私选择页看到）；只记录请求号。 */
    private void sendReceipt(PrivacyRequestRow row, PrivacyRequestType type, UserRow user) {
        try {
            notifications.sendNow(new NotificationSendApi.SendNowCommand(
                    "privacy-" + row.requestNo,
                    "PRIVACY_REQUEST_RECEIVED",
                    "EMAIL",
                    "BUYER",
                    user.id,
                    user.email,
                    Map.of(
                            "requestNo",
                            row.requestNo,
                            "requestType",
                            PrivacyRules.phrase(type),
                            "dueDate",
                            PrivacyRules.formatDueDate(instant(row.dueAt)),
                            "requestsUrl",
                            buyerBaseUrl + "/privacy-choices")));
        } catch (RuntimeException e) {
            log.warn("privacy request receipt not sent: requestNo={}", row.requestNo, e);
        }
    }

    private PrivacyRequestRow byRequestId(String requestId) {
        return requests.selectOne(new QueryWrapper<PrivacyRequestRow>().eq("request_id", requestId));
    }

    private static SubmitResult result(PrivacyRequestRow r) {
        return new SubmitResult(r.requestNo, PrivacyRequestStatus.valueOf(r.status), instant(r.dueAt));
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
