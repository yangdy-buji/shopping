package com.yuanyuan.spi.trend;

/** 合规等级（选品页「合规等级的调度规则」）：平台据此决定能否在生产定时调度。 */
public enum ComplianceClass {
    /** 平台官方 API，按其条款使用：允许定时调度。 */
    OFFICIAL_API,
    /** 有商用授权合同的第三方数据服务：允许定时调度，须登记合同编号与到期日，到期自动停用。 */
    LICENSED_VENDOR,
    /** 人工调研后导入：不调度，只接受导入端口。 */
    OPERATOR_IMPORT;

    /** 能否由定时任务调度（LICENSED_VENDOR 另须合同未过期，由平台判定）。 */
    public boolean schedulable() {
        return this != OPERATOR_IMPORT;
    }
}
