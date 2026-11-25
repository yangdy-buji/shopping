package com.yuanyuan.b2b.api;

/** 采购商邮件链接登录（设计 22-B2B 贸易站 §5.1）。 */
public interface ContactAuthApi {

    /**
     * 给已登记的邮箱发一次性登录链接（30 分钟）。查找、签发、发信都在后台线程：邮箱是否登记，返回值与耗时都一样；
     * 60 秒内同一联系人不再发。邮箱格式不合法 COMMON_INVALID_ARGUMENT。
     *
     * @param language en / zh（邮件与页面语言）
     * @return 前端的冷却秒数（固定值）
     */
    int requestLink(String email, String language, String ip);

    /** 消费邮件里的令牌（登录链接与询盘确认链接通用），联系人置为 ACTIVE。不存在、用过、过期、已匿名化一律 B2B_LINK_INVALID。 */
    ContactSession consume(String token);

    /** @param sessionEpoch 登录时的会话代次，会话里记下，之后用 {@link ContactApi#sessionValid} 核对 */
    record ContactSession(long contactId, String displayName, String language, int sessionEpoch) {

        @Override
        public String toString() {
            return "ContactSession[contactId=" + contactId + "]";
        }
    }
}
