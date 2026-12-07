package com.yuanyuan.aftersale.infrastructure;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 售后模块的行对象（public 字段，列名下划线转驼峰）。 */
public final class AftersaleRows {

    private AftersaleRows() {}

    public static class OrderRow {
        public Long id;
        public String aftersaleNo;
        public String orderNo;
        public String parentOrderNo;
        /** 原子单业务身份（平台 SPI A5）：建单时取 TradeInternalApi.getOrderForAftersale(..).bizCode()，之后不变。 */
        public String bizCode;

        public String payNo;
        public Long userId;
        public Long sellerId;
        public String initiator;
        public String systemTrigger;
        public String type;
        public FulfillmentType fulfillmentType;
        public DeliveryBy deliveryBy;
        public String reasonCode;
        public String responsibility;
        public String description;
        public Boolean policyIn;
        public BigDecimal applyAmount;
        public BigDecimal approvedAmount;
        public BigDecimal refundFreightAmount;
        public BigDecimal sellerBorneFreight;
        public BigDecimal returnLabelFee;
        public BigDecimal giftDeductionAmount;
        public BigDecimal refundTotal;
        public String currency;
        public String status;
        public String subNode;
        public String prevStatus;
        public LocalDateTime nodeDeadlineAt;
        public String interveneStatus;
        public Boolean disputeHold;
        /** 最近一次人工重试退款置 PROCESSING 的时间与操作人（变更 iteration-4 #241）：只经 markRefundRetry 写。 */
        public LocalDateTime refundRetryAt;

        public Long refundRetryBy;

        /** 节点超时处理连续失败次数（变更 iteration-5 #839）：只经 markTimeoutFailed / clearTimeoutFailed 写。 */
        public Integer timeoutFailCount;

        public String returnMethod;
        public String returnAddressSnapshot;
        public String refundNo;
        public String refundStatus;
        public Boolean refundOnScan;
        public String linkedAftersaleNo;
        public Long returnWarehouseId;
        public Boolean reshipWithReturn;
        public String reshipDeliveryNo;
        public String riskFlag;
        public String closeReason;
        public String caseNo;
        public Integer resubmitCount;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
        public LocalDateTime finishedAt;
        public Integer version;
    }

    public static class ItemRow {
        public Long id;
        public String aftersaleNo;
        public Long itemId;
        public Long offerId;
        public Long productId;
        public String title;
        public String itemType;
        public Long parentItemId;
        public String workOrderNo;
        public BigDecimal quantity;
        public BigDecimal lineQuantity;
        public BigDecimal linePayAmount;
        public BigDecimal lineRefundedBefore;
        public BigDecimal maxRefundable;
        public BigDecimal applyAmount;
        public BigDecimal approvedAmount;
        public BigDecimal inspectedAmount;
        /** 服务券退款次数（迭代 5 切片 5A，V202612223264）。 */
        public Integer virtualUses;

        public Boolean restock;
        public String restockCondition;
        public Boolean restocked;
        public String currency;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;

        /** 最终退款金额：验收调低后的金额优先，否则同意金额，未同意时为申请金额。 */
        public BigDecimal effectiveAmount() {
            if (inspectedAmount != null) {
                return inspectedAmount;
            }
            return approvedAmount != null ? approvedAmount : applyAmount;
        }
    }

    public static class GiftRow {
        public Long id;
        public String aftersaleNo;
        public Long giftItemId;
        public Long promotionId;
        public Long offerId;
        public String title;
        public BigDecimal quantity;
        public BigDecimal deductValue;
        public String handling;
        public String result;
        public String currency;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
    }

    public static class SplitRow {
        public Long id;
        public String aftersaleNo;
        public Long itemId;
        public String component;
        public String sourceId;
        public String bearer;
        /** 券用途（COUPON：MARKETING / COMPENSATION）；旧行与其余组件为空（变更 iteration-4 #360）。 */
        public String purpose;

        public BigDecimal amount;
        public String currency;
        public LocalDateTime createdAt;
    }

    public static class LogRow {
        public Long id;
        public String aftersaleNo;
        public String actorType;
        public Long actorId;
        public String action;
        public String fromStatus;
        public String toStatus;
        public String content;
        public BigDecimal proposedAmount;
        public Boolean visibleToBuyer;
        public LocalDateTime createdAt;
    }

    public static class EvidenceRow {
        public Long id;
        public String aftersaleNo;
        public Long logId;
        public String uploaderType;
        public String fileKey;
        public String mimeType;
        public LocalDateTime createdAt;
    }

    public static class ReturnShipmentRow {
        public Long id;
        public String aftersaleNo;
        public String method;
        public String packageNo;
        public String carrierCode;
        public String trackingNo;
        public String labelId;
        public String labelUrl;
        public String qrCodeUrl;
        public BigDecimal labelFee;
        public Boolean chargeBuyer;
        public LocalDateTime labelExpiresAt;
        public String currency;
        public LocalDateTime shipBy;
        public LocalDateTime shippedAt;
        public LocalDateTime signedAt;
        public String signedZip;
        public LocalDateTime inTransitDeadlineAt;
        public String inspectResult;
        public String inspectRemark;
        public Long inspectorId;
        public LocalDateTime inspectedAt;
        public Boolean labelVoided;
        /** 面单购买占位（变更 iteration-4 #240）：只经 claimLabel / releaseLabelClaim 写，不在 updateShipment 里。 */
        public String labelClaimToken;

        public LocalDateTime labelClaimUntil;
        /**
         * 面单失败、在途超时与轨迹异常跟进（变更 iteration-5 #711–#713）：只经 AftersaleMiscMapper 的专用条件更新写，不在 updateShipment 里。
         */
        public Integer labelFailCount;

        public String labelFailReason;
        public LocalDateTime labelRetryAt;
        public LocalDateTime labelFailedAt;
        public LocalDateTime overdueCaseAt;
        public String trackException;
        public LocalDateTime trackExceptionAt;
        public LocalDateTime exceptionCaseAt;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
        public Integer version;
    }

    public static class ReasonRow {
        public String code;
        public String name;
        public String applicableTypes;
        public String applicableItemTypes;
        public String responsibility;
        public Boolean requireEvidence;
        public Boolean buyerSelectable;
        public Integer sortNo;
        public Boolean enabled;
    }

    public static class TimeoutConfigRow {
        public String aftersaleType;
        public String node;
        public String subNode;
        public Integer timeoutMinutes;
        public String timeoutAction;
        public Long updatedBy;
        public LocalDateTime updatedAt;
    }

    /** 本模块按行 / 组件汇总的已退与退款中（有效已退的输入）。 */
    public static class LocalAmountRow {
        public Long itemId;
        public String component;
        public String sourceId;
        public String status;
        public BigDecimal amount;
        public BigDecimal quantity;
    }
}
