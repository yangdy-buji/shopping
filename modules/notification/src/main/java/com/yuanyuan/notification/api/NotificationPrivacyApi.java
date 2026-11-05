package com.yuanyuan.notification.api;

import java.time.Instant;
import java.util.List;

/**
 * 隐私请求在通知模块的处理器（隐私与合规“权利请求编排”；通知与统计 §4“删除请求时删除偏好与站内信，发送日志去标识化”；
 * 一期收尾 A1，设计变更 iteration-4 #306）。调用方：用户模块的隐私派发（通知不能调用用户，由用户同步调用本接口，依赖方向不变）。
 */
public interface NotificationPrivacyApi {

    /** 访问 / 导出：该收件人的站内信（最近 1000 条）。 */
    List<InboxApi.InboxMessageView> exportInbox(String recipientType, long recipientId);

    /** 访问 / 导出：该收件人保存过的通知偏好（迭代 6 切片 6B）。 */
    List<PreferenceExport> exportPreferences(String recipientType, long recipientId);

    /**
     * 删除：删除该收件人的站内信、通知偏好与待重投的载荷（隐私回执、注销确认的载荷除外，到期自动删除，变更 iteration-5 #453）；发送日志只存地址哈希、模板与状态（不含正文与明文地址），按留存期（2 年）保留，不在此删除；
     * 抑制名单只存地址哈希，作为退订、退信记录保留（CAN-SPAM：退订须长期有效）。
     *
     * @return 删除的条数
     */
    int erase(String recipientType, long recipientId);

    record PreferenceExport(String category, String channel, boolean optedIn, String source, Instant updatedAt) {}
}
