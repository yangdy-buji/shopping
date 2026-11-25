package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.b2b.QuoteSent;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/** 报价已发送的信：发到收件联系人登记的邮箱，只有报价号与账户链接，金额与 PDF 登录后看。发送后、发信前被匿名化的不发。 */
@Component("b2bQuoteMailListener")
@NoLockRetry
class QuoteMailListener {

    private final ContactRepository contacts;
    private final ContactTokens tokens;
    private final B2bSecrets secrets;
    private final B2bMails mails;

    QuoteMailListener(ContactRepository contacts, ContactTokens tokens, B2bSecrets secrets, B2bMails mails) {
        this.contacts = contacts;
        this.tokens = tokens;
        this.secrets = secrets;
        this.mails = mails;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(QuoteSent e) {
        ContactRow c = contacts.find(e.contactId()).orElse(null);
        if (c == null || c.emailCipher() == null) {
            return;
        }
        mails.quoteSent(
                c.id(), secrets.decrypt(c.emailCipher()), c.language(), e.bizNo(), tokens.accountUrl(c.language()));
    }
}
