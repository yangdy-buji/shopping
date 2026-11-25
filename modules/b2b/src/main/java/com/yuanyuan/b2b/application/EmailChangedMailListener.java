package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.b2b.ContactEmailChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 更正邮箱后的验证信：发到现在登记的邮箱，地址只在这里解密。已验证（补投）、已匿名化的不发；发信按事件去重。
 * 信里是登录链接，打开即验证；没收到也可以在站点用新邮箱要登录链接。
 */
@Component("b2bEmailChangedMailListener")
@NoLockRetry
class EmailChangedMailListener {

    private static final Logger log = LoggerFactory.getLogger(EmailChangedMailListener.class);

    private final ContactRepository contacts;
    private final ContactTokens tokens;
    private final B2bSecrets secrets;
    private final B2bMails mails;

    EmailChangedMailListener(ContactRepository contacts, ContactTokens tokens, B2bSecrets secrets, B2bMails mails) {
        this.contacts = contacts;
        this.tokens = tokens;
        this.secrets = secrets;
        this.mails = mails;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ContactEmailChanged e) {
        if (!tokens.linkable()) {
            log.warn("b2b email verification not sent: no site url, contactId={}", e.contactId());
            return;
        }
        ContactTokens.Issued issued = tokens.issueVerification(e.contactId()).orElse(null);
        if (issued == null) {
            return;
        }
        String language = contacts.find(e.contactId()).map(ContactRow::language).orElse("en");
        mails.emailChanged(
                e.contactId(),
                secrets.decrypt(issued.emailCipher()),
                language,
                e.eventId(),
                tokens.link(issued.token(), language));
    }
}
