package com.yuanyuan.aftersale.api;

import java.util.List;

/**
 * 管理后台：客服与平台运营（售后“服务接口（Java）”AftersaleAdminApi；调用方 web-admin，写操作与 AuditApi 同一事务）。
 *
 * <p>一期不设独立的平台介入：listInterventions / arbitrate 为二期；客服主管对升级工单的判定以 createOnBehalf(force = true) 强制退款实现
 * （超过 $500 双人复核由 web-admin 按复核规则先行校验），裁决附带赔付由客服域直接建赔付单（变更 iteration-3 #25）。
 * 退款滥用名单的查询与维护归用户模块风控（user.api RiskApi.refundRisk / RiskAdminApi，表 refund_risk），售后不另建（变更 #18）。
 */
public interface AftersaleAdminApi {

    /** 客服代客发起或平台强制退款：initiator = PLATFORM，force = true 时跳过审核直接进入退款（未发货行仍先拦截）。 */
    AftersaleView createOnBehalf(PlatformAftersaleCommand cmd);

    /** 退款失败后人工重试：转调支付（新建渠道尝试）；线下退款登记在支付页。 */
    AftersaleView retryRefund(String aftersaleNo, long operatorId);

    /** 售后超时配置（按类型、节点维护时长与动作 AUTO_APPROVE / AUTO_CLOSE / AUTO_INSPECT / TRANSFER_TO_CS）。 */
    void updateTimeoutConfig(TimeoutConfigCommand cmd);

    List<TimeoutConfigView> listTimeoutConfigs();

    /** 按单号重放超时处理（系统设置“定时任务大盘”，记审计）。 */
    AftersaleView replayTimeout(String aftersaleNo, long operatorId);

    record PlatformAftersaleCommand(
            String requestId,
            long operatorId,
            String orderNo,
            AftersaleType type,
            List<ItemApply> items,
            String reasonCode,
            String description,
            String caseNo,
            boolean force) {}

    /** @param type 为空表示所有类型 */
    record TimeoutConfigCommand(
            long operatorId, AftersaleType type, AftersaleStatus node, int timeoutMinutes, String timeoutAction) {}

    record TimeoutConfigView(AftersaleType type, AftersaleStatus node, int timeoutMinutes, String timeoutAction) {}
}
