package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.b2b.infrastructure.InquiryRepository;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.MineRow;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.b2b.InquirySubmitted;
import java.util.List;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 询盘确认信：发到询盘所属联系人自己的邮箱（不是表单里填的地址），附验证链接。地址只在这里解密。后台手工建的不发（买家没有提交）。
 * 信里只有询盘号、目录标题与链接，不放提交者写的任何文字——否则可以借本站的发信域给别人发内容。
 * 发信幂等按询盘；补投时会另签一个令牌，没用上的 30 分钟后失效。
 */
@Component
@NoLockRetry
class InquiryMailListener {

    private final InquiryRepository inquiries;
    private final ContactRepository contacts;
    private final ContactTokens tokens;
    private final B2bSecrets secrets;
    private final B2bMails mails;

    InquiryMailListener(
            InquiryRepository inquiries,
            ContactRepository contacts,
            ContactTokens tokens,
            B2bSecrets secrets,
            B2bMails mails) {
        this.inquiries = inquiries;
        this.contacts = contacts;
        this.tokens = tokens;
        this.secrets = secrets;
        this.mails = mails;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(InquirySubmitted e) {
        if (InquirySource.MANUAL.name().equals(e.source())) {
            return;
        }
        MineRow inquiry = inquiries.findByNo(e.bizNo()).orElse(null);
        ContactRow contact = contacts.find(e.contactId()).orElse(null);
        if (inquiry == null || contact == null || contact.emailCipher() == null) {
            return;
        }
        String language = inquiry.language();
        ContactTokens.Issued issued = tokens.issueConfirm(contact.id());
        mails.inquiryConfirm(
                contact.id(),
                secrets.decrypt(contact.emailCipher()),
                language,
                inquiry.id(),
                inquiry.inquiryNo(),
                mails.items(inquiries.items(List.of(inquiry.id())), language),
                tokens.link(issued.token(), language));
    }
}
