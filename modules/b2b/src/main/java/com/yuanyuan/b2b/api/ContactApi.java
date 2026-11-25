package com.yuanyuan.b2b.api;

/** 采购商本人的资料。 */
public interface ContactApi {

    /** 联系人是 ACTIVE（打开过邮件链接、没匿名化）。核对会话用 {@link #sessionValid}。 */
    boolean isActive(long contactId);

    /** 会话还能不能用：联系人是 ACTIVE，且登录之后没有更正过邮箱（代次一致）。每次带会话的请求核对。 */
    boolean sessionValid(long contactId, int sessionEpoch);

    /** 不是 ACTIVE 的 B2B_NOT_FOUND。 */
    ContactProfile profile(long contactId);

    /** 邮箱不可改。公司名改了：公司只有本人一个联系人就改名，否则改挂到（按去重键找或新建的）另一家，不影响同事。 */
    ContactProfile update(UpdateContactCommand cmd);

    record ContactProfile(
            long contactId,
            String displayName,
            String email,
            String phone,
            String company,
            String market,
            String language) {

        @Override
        public String toString() {
            return "ContactProfile[contactId=" + contactId + "]";
        }
    }

    /** @param phone、market 可空；language en / zh */
    record UpdateContactCommand(
            long contactId, String displayName, String phone, String company, String market, String language) {

        @Override
        public String toString() {
            return "UpdateContactCommand[contactId=" + contactId + "]";
        }
    }
}
