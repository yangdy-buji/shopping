package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.ContactAuthApi;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.common.BizException;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 采购商邮件链接登录。 */
@Service
class ContactAuthService implements ContactAuthApi {

    private static final int MAX_TOKEN = 128;

    private final ContactRepository repo;
    private final ContactTokens tokens;
    private final LoginLinkSender sender;
    private final B2bSecrets secrets;

    ContactAuthService(ContactRepository repo, ContactTokens tokens, LoginLinkSender sender, B2bSecrets secrets) {
        this.repo = repo;
        this.tokens = tokens;
        this.sender = sender;
        this.secrets = secrets;
    }

    /** 这里不查库：查找也放到后台线程，耗时与邮箱是否登记无关。 */
    @Override
    public int requestLink(String email, String language, String ip) {
        String normalized = B2bFields.email(email);
        sender.send(secrets.emailHash(normalized), B2bFields.language(language));
        return (int) ContactTokens.COOLDOWN.toSeconds();
    }

    @Override
    @Transactional
    public ContactSession consume(String token) {
        String raw = token == null ? "" : token.strip();
        if (raw.isEmpty() || raw.length() > MAX_TOKEN) {
            throw new BizException(B2bError.B2B_LINK_INVALID);
        }
        String hash = secrets.contactTokenHash(raw);
        LocalDateTime now = tokens.now();
        // 加锁顺序：联系人 → 令牌（与签发、匿名化一致）
        long contactId = repo.contactOfToken(hash).orElseThrow(() -> new BizException(B2bError.B2B_LINK_INVALID));
        repo.lock(contactId).orElseThrow(() -> new BizException(B2bError.B2B_LINK_INVALID));
        if (repo.consumeToken(hash, now) == 0) {
            throw new BizException(B2bError.B2B_LINK_INVALID);
        }
        // 已匿名化的 0 行：抛出，令牌的消费随之回滚，链接照样不能用
        if (repo.verify(contactId, now) == 0) {
            throw new BizException(B2bError.B2B_LINK_INVALID);
        }
        ContactRow c = repo.find(contactId).orElseThrow(() -> new BizException(B2bError.B2B_LINK_INVALID));
        return new ContactSession(contactId, secrets.decrypt(c.nameCipher()), c.language(), c.sessionEpoch());
    }
}
