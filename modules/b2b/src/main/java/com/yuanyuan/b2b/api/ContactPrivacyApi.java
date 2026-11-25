package com.yuanyuan.b2b.api;

/** 匿名化联系人（设计 22-B2B 贸易站 §6.4）：不可逆，保留统计。 */
public interface ContactPrivacyApi {

    /**
     * 清联系方式、公司名（没有其他未匿名联系人时）、留言、差异、备注、附件文件名、报价备注与抬头，作废邮件链接；会话随状态立即失效。可重跑。
     * 在调用方事务里（与审计同事务），且是事务里的第一件事；对象存储里的附件之后调 {@link #purgeFiles} 删。不存在 B2B_NOT_FOUND。
     */
    AnonymizeResult anonymize(long contactId);

    /** 删已匿名化联系人的附件对象（事务外）；没删成的返回个数，由 b2b.attachment-purge 每小时重试。 */
    int purgeFiles(long contactId);

    /** @param alreadyAnonymized 之前已匿名化（这次是重跑） */
    record AnonymizeResult(boolean alreadyAnonymized, int opportunities, int inquiries, int attachments) {}
}
