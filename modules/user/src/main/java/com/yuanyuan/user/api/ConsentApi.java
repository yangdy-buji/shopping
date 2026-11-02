package com.yuanyuan.user.api;

import java.util.Map;

/**
 * 同意管理（隐私与合规（美国）“同意与偏好管理”；用户、商家与权限“同意管理”）。consent_state 是同意的唯一来源，
 * consent_record 只追加、作为同意与撤回的证据。调用方：web-buyer（Cookie 同意层、GPC、隐私选择页）。
 *
 * <p>迭代 4 切片 4 实现 record / current / mergeVisitor；canSendMarketing 与 ConsentChanged 事件随营销同意（通知模块副本）
 * 一起做（设计变更 iteration-4 #85）。
 */
public interface ConsentApi {

    String SUBJECT_USER = "USER";
    String SUBJECT_VISITOR = "VISITOR";

    /** 追加 consent_record 并更新 consent_state；状态与文案版本都未变化时不追加（重复提交天然幂等）。返回是否有变化。 */
    boolean record(RecordConsentCommand command);

    /** 当前状态；没有记录的用途不出现在结果中。 */
    Map<ConsentPurpose, ConsentStatus> current(String subjectType, String subjectId);

    /** 访客登录后把匿名状态（含 GPC）合并到账号：逐用途取更严格的一方（DENIED / WITHDRAWN 优先于 GRANTED）。 */
    void mergeVisitor(String visitorId, long userId);

    /**
     * @param subjectType USER / VISITOR
     * @param subjectId 用户 id 或访客 id（浏览器一方 Cookie 中的随机 id，不含个人信息）
     * @param ip 证据（设计 consent_record.ip），可空
     */
    record RecordConsentCommand(
            String requestId,
            String subjectType,
            String subjectId,
            ConsentPurpose purpose,
            ConsentStatus status,
            ConsentSource source,
            String textVersion,
            String ip,
            String userAgent) {}
}
