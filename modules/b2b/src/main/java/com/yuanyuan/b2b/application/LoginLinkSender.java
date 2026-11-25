package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * 后台线程里查联系人、签发令牌、发登录链接。不经事件：令牌原文不能落到事件发布登记表。进程退出丢了就由买家再点一次。
 * 用 sendNow（B2B_LOGIN_LINK 只试一次、不重投：过期的链接没有意义）。
 */
@Component
class LoginLinkSender {

    private static final Logger log = LoggerFactory.getLogger(LoginLinkSender.class);

    private final ContactRepository repo;
    private final ContactTokens tokens;
    private final B2bSecrets secrets;
    private final B2bMails mails;

    LoginLinkSender(ContactRepository repo, ContactTokens tokens, B2bSecrets secrets, B2bMails mails) {
        this.repo = repo;
        this.tokens = tokens;
        this.secrets = secrets;
        this.mails = mails;
    }

    @Async
    public void send(String emailHash, String language) {
        try {
            ContactRow c = repo.findByEmailHash(emailHash).orElse(null);
            if (c == null) {
                return;
            }
            ContactTokens.Issued issued = tokens.issueLogin(c.id()).orElse(null);
            if (issued == null) {
                return;
            }
            mails.loginLink(
                    c.id(),
                    secrets.decrypt(c.emailCipher()),
                    language,
                    issued.id(),
                    tokens.link(issued.token(), language));
        } catch (RuntimeException e) {
            log.warn("b2b login link not sent: cause={}", e.getClass().getSimpleName());
        }
    }
}
