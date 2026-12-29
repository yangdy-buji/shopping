package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import java.util.List;
import java.util.Map;

/**
 * 管理后台“售后处理（异常队列）”（售后“服务接口（Java）”AftersaleSellerApi；调用方 web-admin，一期自营 sellerId = 1，客服与仓库按角色使用；二期商家端复用）。
 * 命令里的 byPlatform = 平台员工代商家处理（变更 iteration-5 #1067），时间线记为平台。
 * 写操作带 requestId 幂等，与 AuditApi 同一事务由 web-admin 记审计。
 *
 * <p>退款金额四层上限：按件（RefundCalculator.maxRefundable）、行可退余额与子单运费余额（交易 getRefundable）在售后校验，支付单可退由支付最终校验；
 * {@link #previewRefund} 给出审核前的试算（变更 iteration-3 #25）。redoService 为服务质量返工。
 */
public interface AftersaleSellerApi {

    /** 队列与列表（query.queue 选异常队列页签）。 */
    PageResult<AftersaleSummaryView> list(long sellerId, AftersaleListQuery query);

    AftersaleDetailView detail(long sellerId, String aftersaleNo);

    /**
     * 退款试算（只读）：按候选同意金额与追加退运费计算每行上限、组件拆分（RefundCalculator.split）、运费余额、扣减项（面单费、赠品扣减）与退款总额；
     * 超过上限的行在 lines[].violation 中说明，不抛错。
     */
    RefundPreviewView previewRefund(RefundPreviewQuery query);

    /**
     * 同意：可按行改金额、追加退运费（取子单运费锁）；退货退款确定退货方式与退货仓（卖家责任自动生成预付面单）；补发决定是否须寄回。
     * 同意金额超过按件上限或行可退余额抛 AFTERSALE_AMOUNT_EXCEEDED，退运费超过运费余额抛 AFTERSALE_FREIGHT_EXCEEDED。
     */
    AftersaleView approve(ApproveAftersaleCommand cmd);

    AftersaleView reject(RejectAftersaleCommand cmd);

    /** 协商：留言或提出新金额，不改变状态；internalNote 只内部可见。 */
    AftersaleView negotiate(NegotiateCommand cmd);

    /**
     * 到仓验收：RESELLABLE / OPEN_BOX / DEFECTIVE / UNSALEABLE 进入退款（补发单进入补发中），MISMATCH 视为拒绝并计入滥用记录；
     * 可按行调低金额（附说明与照片，不高于同意金额）；逐件确认赠品是否退回，未退回的扣减。
     */
    AftersaleView inspect(InspectCommand cmd);

    /** 卖家主动退款（缺货、无法发货）：initiator = SELLER，只适用未发出的行（走拦截）。 */
    AftersaleView initiateRefund(SellerInitiateRefundCommand cmd);

    record RefundPreviewQuery(long sellerId, String aftersaleNo, List<ItemAmount> approvedItems, Money refundFreight) {}

    /**
     * @param maxByQuantity 按件上限
     * @param lineBalance 行可退余额 = 行实付 − 已退 − 退款中
     * @param violation 超限说明（如 EXCEEDS_LINE_BALANCE），正常为空
     */
    record RefundPreviewLine(
            long itemId,
            Quantity quantity,
            Money maxByQuantity,
            Money lineBalance,
            Money approved,
            List<RefundSplit> splits,
            String violation) {}

    /**
     * @param freightBalance 子单运费可退余额（已扣除改地址差额退款）
     * @param refundTotal = Σ同意金额 + 退运费 − 面单费 − 赠品扣减，不小于 0；支付单可退由支付最终校验
     */
    record RefundPreviewView(
            String aftersaleNo,
            List<RefundPreviewLine> lines,
            Money refundFreight,
            Money freightBalance,
            List<RefundSplit> freightSplits,
            Money returnLabelFee,
            Money giftDeduction,
            Money refundTotal,
            boolean valid) {}

    /** @param reshipWithReturn 仅 RESHIP：是否须寄回原件并验收后补发 */
    record ApproveAftersaleCommand(
            String requestId,
            long sellerId,
            long operatorId,
            String aftersaleNo,
            List<ItemAmount> approvedItems,
            Money refundFreight,
            ReturnMethod returnMethod,
            Long returnWarehouseId,
            boolean reshipWithReturn,
            boolean byPlatform) {

        /** 商家自己（或自营员工）操作。 */
        public ApproveAftersaleCommand(
                String requestId,
                long sellerId,
                long operatorId,
                String aftersaleNo,
                List<ItemAmount> approvedItems,
                Money refundFreight,
                ReturnMethod returnMethod,
                Long returnWarehouseId,
                boolean reshipWithReturn) {
            this(
                    requestId,
                    sellerId,
                    operatorId,
                    aftersaleNo,
                    approvedItems,
                    refundFreight,
                    returnMethod,
                    returnWarehouseId,
                    reshipWithReturn,
                    false);
        }
    }

    record RejectAftersaleCommand(
            String requestId,
            long sellerId,
            long operatorId,
            String aftersaleNo,
            String reason,
            List<String> evidenceFileKeys,
            boolean byPlatform) {

        /** 商家自己（或自营员工）操作。 */
        public RejectAftersaleCommand(
                String requestId,
                long sellerId,
                long operatorId,
                String aftersaleNo,
                String reason,
                List<String> evidenceFileKeys) {
            this(requestId, sellerId, operatorId, aftersaleNo, reason, evidenceFileKeys, false);
        }
    }

    record NegotiateCommand(
            String requestId,
            long sellerId,
            long operatorId,
            String aftersaleNo,
            String message,
            Money proposedAmount,
            boolean internalNote,
            boolean byPlatform) {

        /** 商家自己（或自营员工）操作。 */
        public NegotiateCommand(
                String requestId,
                long sellerId,
                long operatorId,
                String aftersaleNo,
                String message,
                Money proposedAmount,
                boolean internalNote) {
            this(requestId, sellerId, operatorId, aftersaleNo, message, proposedAmount, internalNote, false);
        }
    }

    /**
     * @param restockItemIds 回补可售的行（其余按验收结果计残次）
     * @param giftReturned key = 赠品订单行 id
     * @param inspectedAmounts 可空：按行调低后的金额，不高于同意金额
     */
    record InspectCommand(
            String requestId,
            long sellerId,
            long operatorId,
            String aftersaleNo,
            InspectResult result,
            String remark,
            List<String> evidenceFileKeys,
            List<Long> restockItemIds,
            Map<Long, Boolean> giftReturned,
            Map<Long, Money> inspectedAmounts,
            boolean byPlatform) {

        /** 商家自己（或自营员工）操作。 */
        public InspectCommand(
                String requestId,
                long sellerId,
                long operatorId,
                String aftersaleNo,
                InspectResult result,
                String remark,
                List<String> evidenceFileKeys,
                List<Long> restockItemIds,
                Map<Long, Boolean> giftReturned,
                Map<Long, Money> inspectedAmounts) {
            this(
                    requestId,
                    sellerId,
                    operatorId,
                    aftersaleNo,
                    result,
                    remark,
                    evidenceFileKeys,
                    restockItemIds,
                    giftReturned,
                    inspectedAmounts,
                    false);
        }
    }

    /** 已完成服务的质量问题（INSTALL_QUALITY）：安排免费重新上门，售后单以 SERVICE_REDONE 关闭（迭代 6 切片 6A）。 */
    AftersaleView redoService(RedoServiceCommand cmd);

    record RedoServiceCommand(
            String requestId, long sellerId, long operatorId, String aftersaleNo, String remark, boolean byPlatform) {

        /** 商家自己（或自营员工）操作。 */
        public RedoServiceCommand(String requestId, long sellerId, long operatorId, String aftersaleNo, String remark) {
            this(requestId, sellerId, operatorId, aftersaleNo, remark, false);
        }
    }

    record SellerInitiateRefundCommand(
            String requestId,
            long sellerId,
            long operatorId,
            String orderNo,
            List<ItemApply> items,
            String reasonCode,
            String description,
            boolean byPlatform) {

        /** 商家自己（或自营员工）操作。 */
        public SellerInitiateRefundCommand(
                String requestId,
                long sellerId,
                long operatorId,
                String orderNo,
                List<ItemApply> items,
                String reasonCode,
                String description) {
            this(requestId, sellerId, operatorId, orderNo, items, reasonCode, description, false);
        }
    }
}
