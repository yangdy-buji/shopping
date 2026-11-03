package com.yuanyuan.notification.api;

import java.util.List;

/**
 * 隐私请求在通知模块的处理器（隐私与合规“权利请求编排”；通知与统计 §4“删除请求时删除偏好与站内信，发送日志去标识化”；
 * 一期收尾 A1，设计变更 iteration-4 #306）。调用方：用户模块的隐私派发（通知不能调用用户，由用户同步调用本接口，依赖方向不变）。
 */
public interface NotificationPrivacyApi {

    /** 访问 / 导出：该收件人的站内信（最近 1000 条）。 */
    List<InboxApi.InboxMessageView> exportInbox(String recipientType, long recipientId);

    /**
     * 删除：删除该收件人的站内信；发送日志只存地址哈希、模板与状态（不含正文与明文地址），按留存期（2 年）保留，不在此删除。
     *
     * @return 删除的站内信条数
     */
    int erase(String recipientType, long recipientId);
}
