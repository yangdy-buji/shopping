package com.yuanyuan.cs.api;

/**
 * 内部调用（客服 §4 CsCaseInternalApi；调用方：售后）：系统转客服——买家升级（AFTERSALE_ESCALATION）、节点超时 TRANSFER_TO_CS（AFTERSALE_TRANSFER）、
 * 退货在途超时（RETURN_IN_TRANSIT，不限售后单状态，含首扫即退已退款）、已出库行的拦截待办（INTERCEPT_FAILED）、INR 核实（NOT_RECEIVED_REVIEW）、
 * 退货面单生成失败（RETURN_LABEL_FAILED，变更 iteration-5 #711）、退货包裹轨迹异常（RETURN_EXCEPTION，#713）等。售后单本身不迁移状态。
 * 来源类型不设白名单（最长 24 个字符）。
 * 迭代 3 新增，实现随切片 5（切片 3 先用替身）。
 */
public interface CsCaseInternalApi {

    /** 幂等键 sourceType + sourceNo；返回工单号。 */
    String openSystemCase(OpenSystemCaseCommand cmd);

    /**
     * @param sourceType 见类注释
     * @param sourceNo 通常为售后单号
     */
    record OpenSystemCaseCommand(
            String sourceType,
            String sourceNo,
            String orderNo,
            String aftersaleNo,
            long buyerId,
            long sellerId,
            String subject,
            Priority priority) {}
}
