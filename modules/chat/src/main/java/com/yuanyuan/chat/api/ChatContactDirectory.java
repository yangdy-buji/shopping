package com.yuanyuan.chat.api;

import java.util.Optional;

/** 采购商联系人的收件地址（端口，b2b 实现；没有实现时不发离线邮件）。 */
public interface ChatContactDirectory {

    Optional<ContactAddress> find(long contactId);

    /**
     * @param locale 邮件语言 en-US / zh-CN
     * @param verified 邮箱已验证（登录过）；没验证不发
     */
    record ContactAddress(String email, String locale, String displayName, boolean verified) {

        @Override
        public String toString() {
            return "ContactAddress[verified=" + verified + "]";
        }
    }
}
