package com.yuanyuan.chat.api;

import java.util.Optional;

/** 采购商联系人（端口，b2b 实现；没有实现时不发离线邮件）。 */
public interface ChatContactDirectory {

    /** 不存在或已匿名化返回空：不再绑定、不再建会话。 */
    Optional<ContactAddress> find(long contactId);

    /** 联系人是否还有效（存在且没匿名化），不取收件地址。 */
    default boolean valid(long contactId) {
        return find(contactId).isPresent();
    }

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
