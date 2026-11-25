package com.yuanyuan.chat.api;

/** 聊天内容匿名化（调用方 b2b、web-admin）：清正文、译文、总结、页面与访客归属，保留统计；重复调用安全。 */
public interface ChatPrivacyApi {

    /** 该联系人名下的全部会话与访客凭证。返回处理的会话数。 */
    int anonymizeContact(long contactId);

    /** 单个会话（未登录时提交了联系方式的会话没有联系人 id，由商机的会话号处理）。不存在或已匿名化返回 false。 */
    boolean anonymizeSession(long sessionId);
}
