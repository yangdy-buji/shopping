package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.util.List;

/**
 * 买家端售后（售后“服务接口（Java）”AftersaleBuyerApi；调用方 web-buyer，buyerId 由接口层从登录态填入）。所有写接口带 requestId 幂等（重复请求返回第一次的结果）；
 * 订单或售后单不属于该买家时 AFTERSALE_NOT_FOUND。
 *
 * <p>付款后取消（冷静期一键取消 / 申请取消）不在本接口：买家经交易 BuyerOrderApi.cancel 发起，交易发 OrderCancelRequested，售后建系统单（变更 iteration-3 #24）。
 * 一期不开放平台介入：applyIntervene 不放，买家对结果有异议时 escalate 建客服工单（变更 #25）。礼品退货码（收礼人自助）为二期。
 */
public interface AftersaleBuyerApi {

    /**
     * 订单行可申请的类型、原因、按件可退上限（shop-pricing-core RefundCalculator.maxRefundable，输入取交易 getRefundable）、退货方式与面单费、
     * 须一并退回的赠品与会被联动退款的服务；只读。INR 在签收后 48 小时内或未过承诺送达上限时不开放（notAllowedReason 说明）。
     */
    EligibilityView checkEligibility(EligibilityQuery query);

    /**
     * 申请：政策内（窗口内、原因可退、凭证齐、不在滥用名单）自动批准并给出退货方式；政策外进 WAIT_SELLER_AUDIT；未发货仅退款直接 INTERCEPTING。
     * 创建前同步调交易 pauseAutoComplete。须退赠品时 giftChoices 必填（AFTERSALE_GIFT_CHOICE_REQUIRED）。
     */
    AftersaleView apply(ApplyAftersaleCommand cmd);

    /**
     * 未收到货（INR）申报：等同 apply(type = REFUND_ONLY_SHIPPED, reasonCode = NOT_RECEIVED)，preferReship 表示买家选补发；
     * 按签收证明、风险分与历史 INR 次数判定，低风险小额自动退款或补发，其余转客服（设计表格列有 reportNotReceived，Java 块缺，变更 #25）。
     */
    AftersaleView reportNotReceived(ReportNotReceivedCommand cmd);

    /**
     * 退回发件人（地址原因）的系统单在 7 天内（WAIT_SELLER_AUDIT / RTS_CHOICE，买家动作 CHOOSE_REDELIVERY）选择：reship = true 改到 shipTo
     * 免费重发一次（转 RESHIP，金额 0；退回的货先按到仓回补再按补发扣减），false 立即退款。超时未选按原设计维持仅退款（变更 iteration-4 #382）。
     */
    AftersaleView resolveReturnToSender(ResolveReturnToSenderCommand cmd);

    /** 只允许在 WAIT_SELLER_AUDIT / WAIT_BUYER_RETURN / REJECTED 撤销；撤销时作废未使用的退货面单。 */
    AftersaleView cancel(CancelAftersaleCommand cmd);

    /** 待审核时修改，或被拒后修改重提。 */
    AftersaleView modify(ModifyAftersaleCommand cmd);

    /** 买家自寄时填写退货运单（运费自理）；幂等键 aftersaleNo + trackingNo。 */
    AftersaleView submitReturnShipment(SubmitReturnShipmentCommand cmd);

    /** 取已生成的退货面单（下载退货标签 / 二维码）；无面单返回 null。 */
    ReturnLabelView getReturnLabel(long buyerId, String aftersaleNo);

    /** 对处理结果有异议或长时间未处理：联系客服升级，售后调客服 openSystemCase（source = AFTERSALE_ESCALATION），返回工单号；售后单状态不变。 */
    String escalate(EscalateCommand cmd);

    PageResult<AftersaleSummaryView> list(long buyerId, AftersaleListQuery query);

    AftersaleDetailView detail(long buyerId, String aftersaleNo);

    record EligibilityQuery(long buyerId, String orderNo, long itemId) {}

    record ReasonOption(String code, String name, Responsibility responsibility, boolean requireEvidence) {}

    record GiftToReturnView(
            long giftItemId, long offerId, String title, Quantity quantity, Money deductIfNotReturned) {}

    record LinkedServiceView(long itemId, String title, String workOrderStatus, Money refundable) {}

    /**
     * @param maxQuantity 可申请的剩余件数
     * @param maxRefundable 按剩余全部件数申请时的上限（= 行可退余额）；按件上限随数量由前端调 checkEligibility 或在 apply 时校验
     * @param returnMethods 可选退货方式（政策内为 PREPAID_LABEL / QR_CODE，免退货为 RETURNLESS）
     * @param estimatedLabelFee 买家责任原因时从退款扣除的面单费估算
     * @param policyIn 按当前选择预判是否政策内
     * @param refundByQuantity 按件预估可退（第 i 项 = 申请 i + 1 件，至剩余件数；与 apply 同一算法 RefundMath.quantityCap，
     *     买家端申请页只展示，不在前端折算；变更 iteration-5 #744）。不可申请或非实物商品行为空
     * @param deadlineKind deadline 是哪种截止（cn-#64）：{@code RETURN} 无理由退货截止，{@code QUALITY} 无理由期已过或商品不可无理由退货、
     *     只能按质量问题申请的截止；没有 deadline 时为 null。申请页按它显示不同说明，不让买家把质量问题期限当成无理由期限
     * @param pickupAddressRequired 选快递上门取件（PREPAID_LABEL）时必须另选取件地址（自提订单的收货地址是门店，cn-#144）
     * @param qualityHours 生鲜：签收或自提后多少小时内可按质量问题申请仅退款（cn-#145），deadline 精确到时分；不是生鲜为 null
     */
    record EligibilityView(
            List<AftersaleType> allowedTypes,
            List<ReasonOption> reasons,
            Quantity maxQuantity,
            Money maxRefundable,
            Instant deadline,
            String notAllowedReason,
            List<ReturnMethod> returnMethods,
            Money estimatedLabelFee,
            boolean policyIn,
            List<GiftToReturnView> giftsToReturn,
            List<LinkedServiceView> linkedServices,
            VirtualRefundView virtual,
            List<Money> refundByQuantity,
            String deadlineKind,
            boolean pickupAddressRequired,
            Integer qualityHours) {

        public static final String DEADLINE_RETURN = "RETURN";
        public static final String DEADLINE_QUALITY = "QUALITY";

        /** 追加 deadlineKind 前的构造器（有 deadline 时按无理由截止）。 */
        public EligibilityView(
                List<AftersaleType> allowedTypes,
                List<ReasonOption> reasons,
                Quantity maxQuantity,
                Money maxRefundable,
                Instant deadline,
                String notAllowedReason,
                List<ReturnMethod> returnMethods,
                Money estimatedLabelFee,
                boolean policyIn,
                List<GiftToReturnView> giftsToReturn,
                List<LinkedServiceView> linkedServices,
                VirtualRefundView virtual,
                List<Money> refundByQuantity) {
            this(
                    allowedTypes,
                    reasons,
                    maxQuantity,
                    maxRefundable,
                    deadline,
                    notAllowedReason,
                    returnMethods,
                    estimatedLabelFee,
                    policyIn,
                    giftsToReturn,
                    linkedServices,
                    virtual,
                    refundByQuantity,
                    deadline == null ? null : DEADLINE_RETURN,
                    false,
                    null);
        }

        /** 追加 refundByQuantity 前的构造器（按件预估为空）。 */
        public EligibilityView(
                List<AftersaleType> allowedTypes,
                List<ReasonOption> reasons,
                Quantity maxQuantity,
                Money maxRefundable,
                Instant deadline,
                String notAllowedReason,
                List<ReturnMethod> returnMethods,
                Money estimatedLabelFee,
                boolean policyIn,
                List<GiftToReturnView> giftsToReturn,
                List<LinkedServiceView> linkedServices,
                VirtualRefundView virtual) {
            this(
                    allowedTypes,
                    reasons,
                    maxQuantity,
                    maxRefundable,
                    deadline,
                    notAllowedReason,
                    returnMethods,
                    estimatedLabelFee,
                    policyIn,
                    giftsToReturn,
                    linkedServices,
                    virtual,
                    List.of());
        }

        /** 追加 virtual 前的构造器（实物）。 */
        public EligibilityView(
                List<AftersaleType> allowedTypes,
                List<ReasonOption> reasons,
                Quantity maxQuantity,
                Money maxRefundable,
                Instant deadline,
                String notAllowedReason,
                List<ReturnMethod> returnMethods,
                Money estimatedLabelFee,
                boolean policyIn,
                List<GiftToReturnView> giftsToReturn,
                List<LinkedServiceView> linkedServices) {
            this(
                    allowedTypes,
                    reasons,
                    maxQuantity,
                    maxRefundable,
                    deadline,
                    notAllowedReason,
                    returnMethods,
                    estimatedLabelFee,
                    policyIn,
                    giftsToReturn,
                    linkedServices,
                    null);
        }
    }

    /**
     * 虚拟商品可退（迭代 5 切片 5A）：服务券按次、凭证按份，金额为全部可退时的履约报价。
     *
     * @param type VOUCHER / CREDENTIAL
     * @param maxUses 服务券可退次数（凭证为 0）
     * @param maxQuantity 凭证可退份数（服务券为 0）
     * @param block 不可直接退的原因（NON_REFUNDABLE / CREDENTIAL_VIEWED：可申请，客服核实；NOTHING_LEFT / NOT_ISSUED：不可申请）
     */
    record VirtualRefundView(
            String type, boolean refundable, int maxUses, Quantity maxQuantity, Money amount, String block) {}

    /** @param pickupFrom 上门取件地址（自提订单选快递上门取件时必填，cn-#144）；快递订单为空，从原收货地址取件 */
    record ApplyAftersaleCommand(
            String requestId,
            long buyerId,
            String orderNo,
            AftersaleType type,
            List<ItemApply> items,
            List<GiftChoice> giftChoices,
            String reasonCode,
            String description,
            List<String> evidenceFileKeys,
            ReturnMethod returnMethod,
            RedeliveryAddress pickupFrom) {

        public ApplyAftersaleCommand(
                String requestId,
                long buyerId,
                String orderNo,
                AftersaleType type,
                List<ItemApply> items,
                List<GiftChoice> giftChoices,
                String reasonCode,
                String description,
                List<String> evidenceFileKeys,
                ReturnMethod returnMethod) {
            this(
                    requestId,
                    buyerId,
                    orderNo,
                    type,
                    items,
                    giftChoices,
                    reasonCode,
                    description,
                    evidenceFileKeys,
                    returnMethod,
                    null);
        }
    }

    record ReportNotReceivedCommand(
            String requestId,
            long buyerId,
            String orderNo,
            List<ItemApply> items,
            boolean preferReship,
            String description,
            List<String> evidenceFileKeys) {}

    record CancelAftersaleCommand(String requestId, long buyerId, String aftersaleNo) {}

    /** @param shipTo reship = true 时必填（web-buyer 按买家地址簿解析） */
    record ResolveReturnToSenderCommand(
            String requestId, long buyerId, String aftersaleNo, boolean reship, RedeliveryAddress shipTo) {}

    /** 重发收货地址，或自提订单退货的上门取件地址（含个人信息：只在内存与密文列中出现，不进日志与事件）。 */
    record RedeliveryAddress(
            String name,
            String street1,
            String street2,
            String city,
            String state,
            String zip,
            String country,
            String phone,
            String district,
            String regionCode) {

        /** 美国地址：没有区县与区划代码。 */
        public RedeliveryAddress(
                String name,
                String street1,
                String street2,
                String city,
                String state,
                String zip,
                String country,
                String phone) {
            this(name, street1, street2, city, state, zip, country, phone, null, null);
        }

        /** 掩码：只露州与邮编前 3 位，避免日志与异常拼接带出明文地址。 */
        @Override
        public String toString() {
            return "RedeliveryAddress[name=***, street1=***, street2=***, city=***, state=" + state + ", zip="
                    + (zip == null || zip.length() < 3 ? "***" : zip.substring(0, 3) + "**") + ", country=" + country
                    + ", phone=***]";
        }
    }

    record ModifyAftersaleCommand(
            String requestId,
            long buyerId,
            String aftersaleNo,
            List<ItemApply> items,
            List<GiftChoice> giftChoices,
            String reasonCode,
            String description,
            List<String> evidenceFileKeys) {}

    record SubmitReturnShipmentCommand(
            String requestId, long buyerId, String aftersaleNo, String carrierCode, String trackingNo) {}

    record EscalateCommand(String requestId, long buyerId, String aftersaleNo, String reason) {}
}
