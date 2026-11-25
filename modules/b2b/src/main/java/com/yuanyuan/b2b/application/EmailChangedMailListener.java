package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.b2b.infrastructure.EmailChangeRepository;
import com.yuanyuan.b2b.infrastructure.EmailChangeRepository.Change;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.b2b.ContactEmailChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 更正邮箱后的两封信，各自补投：给新邮箱的验证链接（打开即验证；没收到也可以在站点用新邮箱要登录链接），给旧邮箱的通知（更正前验证过的才发，不含新邮箱）。
 * 地址只在这里解密。已验证、已匿名化、又被更正的不发；发信按每次更正去重。
 */
@Component("b2bEmailChangedMailListener")
@NoLockRetry
class EmailChangedMailListener {

    private static final Logger log = LoggerFactory.getLogger(EmailChangedMailListener.class);

    private final ContactRepository contacts;
    private final EmailChangeRepository changes;
    private final ContactTokens tokens;
    private final B2bSecrets secrets;
    private final B2bMails mails;

    EmailChangedMailListener(
            ContactRepository contacts,
            EmailChangeRepository changes,
            ContactTokens tokens,
            B2bSecrets secrets,
            B2bMails mails) {
        this.contacts = contacts;
        this.changes = changes;
        this.tokens = tokens;
        this.secrets = secrets;
        this.mails = mails;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void verifyNew(ContactEmailChanged e) {
        Change change = changes.find(e.changeId()).orElse(null);
        if (change == null) {
            return;
        }
        if (!tokens.linkable()) {
            log.warn("b2b email verification not sent: no site url, contactId={}", e.contactId());
            return;
        }
        ContactTokens.Issued issued =
                tokens.issueVerification(e.contactId(), change.newEmailHash()).orElse(null);
        if (issued == null) {
            return;
        }
        String language = language(e.contactId());
        mails.emailVerify(
                e.contactId(),
                secrets.decrypt(issued.emailCipher()),
                language,
                change.id(),
                tokens.link(issued.token(), language));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void noticeOld(ContactEmailChanged e) {
        Change change = changes.find(e.changeId()).orElse(null);
        if (change == null || change.notifiedAt() != null || !"ACTIVE".equals(change.oldStatus())) {
            return;
        }
        // 临时故障抛出，由补投重试；次数用尽、地址被拒等会正常返回，那不算通知到了
        if (mails.emailChanged(
                e.contactId(), secrets.decrypt(change.oldEmailCipher()), language(e.contactId()), change.id())) {
            changes.markNotified(change.id(), tokens.now());
        } else {
            log.warn("b2b email change notice not delivered: contactId={}, change={}", e.contactId(), change.id());
        }
    }

    private String language(long contactId) {
        return contacts.find(contactId).map(ContactRow::language).orElse("en");
    }
}
