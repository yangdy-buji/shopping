package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.chat.api.ChatContactDirectory;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 聊天要的联系人：收件地址与是否还有效（已匿名化的没有）。 */
@Component
class ChatContacts implements ChatContactDirectory {

    private final ContactRepository contacts;
    private final B2bSecrets secrets;

    ChatContacts(ContactRepository contacts, B2bSecrets secrets) {
        this.contacts = contacts;
        this.secrets = secrets;
    }

    @Override
    public Optional<ContactAddress> find(long contactId) {
        return contacts.find(contactId)
                .filter(c -> !"ANONYMIZED".equals(c.status()))
                .map(this::address);
    }

    @Override
    public boolean valid(long contactId) {
        return contacts.status(contactId).filter(s -> !"ANONYMIZED".equals(s)).isPresent();
    }

    private ContactAddress address(ContactRow c) {
        return new ContactAddress(
                secrets.decrypt(c.emailCipher()),
                "zh".equals(c.language()) ? "zh-CN" : "en-US",
                secrets.decrypt(c.nameCipher()),
                c.active());
    }
}
