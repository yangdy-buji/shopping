package com.yuanyuan.user.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.user.ConsentChanged;
import com.yuanyuan.user.api.ConsentApi;
import com.yuanyuan.user.api.ConsentPurpose;
import com.yuanyuan.user.api.ConsentSource;
import com.yuanyuan.user.api.ConsentStatus;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.PrivacyRules;
import com.yuanyuan.user.infrastructure.ConsentRecordMapper;
import com.yuanyuan.user.infrastructure.ConsentRecordRow;
import com.yuanyuan.user.infrastructure.ConsentStateMapper;
import com.yuanyuan.user.infrastructure.ConsentStateRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 同意管理：consent_record 只追加（证据：来源、文案版本、IP、UA），consent_state 为当前状态（唯一来源）。
 * 状态与文案版本都未变化时不追加，前端重复保存不会放大写入。
 */
@Service
class ConsentService implements ConsentApi {

    private final ConsentRecordMapper records;
    private final ConsentStateMapper states;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    ConsentService(
            ConsentRecordMapper records, ConsentStateMapper states, ApplicationEventPublisher events, Clock clock) {
        this.records = records;
        this.states = states;
        this.events = events;
        this.clock = clock;
    }

    @Override
    @Transactional
    public boolean record(RecordConsentCommand c) {
        validate(c);
        ConsentStateRow cur = states.findBySubject(c.subjectType(), c.subjectId()).stream()
                .filter(s -> c.purpose().name().equals(s.purpose))
                .findFirst()
                .orElse(null);
        if (cur != null && c.status().name().equals(cur.status) && Objects.equals(c.textVersion(), cur.textVersion)) {
            return false;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        ConsentRecordRow r = new ConsentRecordRow();
        r.subjectType = c.subjectType();
        r.subjectId = c.subjectId();
        r.purpose = c.purpose().name();
        r.status = c.status().name();
        r.source = c.source().name();
        r.textVersion = c.textVersion();
        r.ip = PrivacyRules.truncate(c.ip(), 45);
        r.userAgent = PrivacyRules.truncate(c.userAgent(), 512);
        r.createdAt = now;
        records.insert(r);
        states.upsert(c.subjectType(), c.subjectId(), r.purpose, r.status, r.textVersion, now);
        events.publishEvent(new ConsentChanged(
                DomainEvent.newEventId(),
                c.subjectType() + ":" + c.subjectId(),
                clock.instant(),
                c.subjectType(),
                c.subjectId(),
                r.purpose,
                r.status,
                r.source,
                r.textVersion,
                BizCoded.NONE));
        return true;
    }

    @Override
    public boolean canSendMarketing(long userId, ConsentPurpose channel) {
        return current(SUBJECT_USER, String.valueOf(userId)).get(channel) == ConsentStatus.GRANTED;
    }

    @Override
    public Map<ConsentPurpose, ConsentStatus> current(String subjectType, String subjectId) {
        Map<ConsentPurpose, ConsentStatus> out = new EnumMap<>(ConsentPurpose.class);
        if (subjectType == null || subjectId == null) {
            return out;
        }
        for (ConsentStateRow s : states.findBySubject(subjectType, subjectId)) {
            out.put(ConsentPurpose.valueOf(s.purpose), ConsentStatus.valueOf(s.status));
        }
        return out;
    }

    @Override
    @Transactional
    public void mergeVisitor(String visitorId, long userId) {
        if (!PrivacyRules.validVisitorId(visitorId)) {
            return;
        }
        String uid = String.valueOf(userId);
        Map<ConsentPurpose, ConsentStatus> user = current(SUBJECT_USER, uid);
        for (ConsentStateRow v : states.findBySubject(SUBJECT_VISITOR, visitorId)) {
            ConsentPurpose p = ConsentPurpose.valueOf(v.purpose);
            ConsentStatus merged = PrivacyRules.stricter(ConsentStatus.valueOf(v.status), user.get(p));
            if (merged != user.get(p)) {
                record(new RecordConsentCommand(
                        null,
                        SUBJECT_USER,
                        uid,
                        p,
                        merged,
                        ConsentSource.BANNER, // consent_state 不存来源；访客侧的原始来源（含 GPC）已在 consent_record 留证
                        v.textVersion,
                        null,
                        null));
            }
        }
    }

    private static void validate(RecordConsentCommand c) {
        boolean subjectOk = SUBJECT_USER.equals(c.subjectType())
                ? c.subjectId() != null && c.subjectId().matches("^[0-9]{1,20}$")
                : SUBJECT_VISITOR.equals(c.subjectType()) && PrivacyRules.validVisitorId(c.subjectId());
        if (!subjectOk
                || c.purpose() == null
                || c.status() == null
                || c.source() == null
                || !PrivacyRules.validTextVersion(c.textVersion())) {
            throw new BizException(
                    UserError.USER_PRIVACY_REQUEST_INVALID,
                    MessageText.variant(UserError.USER_PRIVACY_REQUEST_INVALID, "consentCommand"));
        }
    }
}
