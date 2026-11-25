package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.b2b.infrastructure.InquiryRepository;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.MineRow;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.b2b.InquirySubmitted;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 询盘确认信：发到询盘所属联系人自己的邮箱（不是表单里填的地址），附验证链接。地址只在这里解密。后台手工建的不发（买家没有提交）。
 * 信里只有询盘号、目录标题与链接，不放提交者写的任何文字——否则可以借本站的发信域给别人发内容。
 * 发信幂等按询盘；补投时用同一个令牌（延长有效期）。同一联系人 24 小时内最多 5 封，超过只在时间线记一笔。
 */
@Component
@NoLockRetry
class InquiryMailListener {

    private static final Logger log = LoggerFactory.getLogger(InquiryMailListener.class);

    private final InquiryRepository inquiries;
    private final OpportunityRepository opportunities;
    private final ContactRepository contacts;
    private final ContactTokens tokens;
    private final B2bSecrets secrets;
    private final B2bMails mails;
    private final IdGenerator ids;

    InquiryMailListener(
            InquiryRepository inquiries,
            OpportunityRepository opportunities,
            ContactRepository contacts,
            ContactTokens tokens,
            B2bSecrets secrets,
            B2bMails mails,
            IdGenerator ids) {
        this.ids = ids;
        this.inquiries = inquiries;
        this.opportunities = opportunities;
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
        if (!tokens.linkable()) {
            log.warn("b2b inquiry {} confirm mail not sent: no site url", inquiry.inquiryNo());
            skipped(inquiry, "NO_SITE_URL");
            return;
        }
        ContactTokens.Issued issued = tokens.issueConfirm(contact.id(), inquiry.id(), inquiry.createdAt())
                .orElse(null);
        if (issued == null) {
            skipped(inquiry, tokens.tooOld(inquiry.createdAt()) ? "TOO_OLD" : "DAILY_LIMIT");
            return;
        }
        mails.inquiryConfirm(
                contact.id(),
                secrets.decrypt(contact.emailCipher()),
                language,
                inquiry.id(),
                inquiry.inquiryNo(),
                mails.items(inquiries.items(List.of(inquiry.id())), language),
                tokens.link(issued.token(), language));
    }

    private void skipped(MineRow inquiry, String reason) {
        opportunities.insertEventOnce(
                ids.nextId(),
                inquiry.opportunityId(),
                "EMAIL",
                inquiry.id(),
                "{\"mail\":\"INQUIRY_CONFIRM\",\"skipped\":\"" + reason + "\"}",
                tokens.now());
    }
}
