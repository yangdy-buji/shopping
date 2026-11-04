package com.yuanyuan.cs.application;

import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.cs.api.GuestContactApi.ContactView;
import com.yuanyuan.cs.infrastructure.ContactMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 站外请求方联系方式（cs_contact）：姓名 / 邮箱 JSON 经 AES-GCM（SecretCipher）加密，email_hash 供检索与隐私请求
 * （隐私与合规“站外请求方联系方式加密存储”；变更 iteration-4 #304、#310）。
 */
@Component
class GuestContacts {

    private final ContactMapper contacts;
    private final SecretCipher cipher;
    private final JsonMapper json;
    private final Clock clock;
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc;

    GuestContacts(
            ContactMapper contacts,
            @Lazy SecretCipher cipher,
            JsonMapper json,
            Clock clock,
            org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.contacts = contacts;
        this.cipher = cipher;
        this.json = json;
        this.clock = clock;
    }

    /** 已有则不覆盖（INSERT IGNORE）；email / name 可空（只有哈希时存空 JSON）。 */
    void save(String caseNo, String emailHash, String email, String name) {
        save(caseNo, emailHash, email, name, null, null);
    }

    /** 权利人（侵权通知）另存电话与地址（§512(c)(3)(A)(iv)）。 */
    void save(String caseNo, String emailHash, String email, String name, String phone, String address) {
        Map<String, String> m = new LinkedHashMap<>();
        if (email != null && !email.isBlank()) {
            m.put("email", email.trim());
        }
        if (name != null && !name.isBlank()) {
            m.put("name", name.trim());
        }
        if (phone != null && !phone.isBlank()) {
            m.put("phone", phone.trim());
        }
        if (address != null && !address.isBlank()) {
            m.put("address", address.trim());
        }
        contacts.insertIgnore(
                caseNo,
                cipher.encrypt(json.writeValueAsString(m).getBytes(StandardCharsets.UTF_8)),
                emailHash,
                CsSupport.ldt(clock.instant()));
    }

    ContactView reveal(String caseNo) {
        // MyBatis 把单列 VARBINARY 按集合映射，这里用 JdbcClient 读字节
        byte[] c = caseNo == null
                ? null
                : jdbc.sql("SELECT contact_cipher FROM cs_contact WHERE case_no = :no")
                        .param("no", caseNo)
                        .query((rs, i) -> rs.getBytes(1))
                        .optional()
                        .orElse(null);
        if (c == null) {
            return null;
        }
        Map<?, ?> m = json.readValue(new String(cipher.decrypt(c), StandardCharsets.UTF_8), Map.class);
        Object email = m.get("email");
        Object name = m.get("name");
        Object phone = m.get("phone");
        Object address = m.get("address");
        return new ContactView(
                caseNo,
                email == null ? null : email.toString(),
                name == null ? null : name.toString(),
                phone == null ? null : phone.toString(),
                address == null ? null : address.toString());
    }

    List<String> casesOf(String emailHash) {
        return contacts.casesByEmailHash(emailHash);
    }

    void delete(String caseNo) {
        contacts.delete(caseNo);
    }
}
