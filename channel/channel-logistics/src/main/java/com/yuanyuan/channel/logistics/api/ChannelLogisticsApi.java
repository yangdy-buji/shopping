package com.yuanyuan.channel.logistics.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 物流渠道出站接口（专题“系统交互”§2 ChannelLogisticsApi）：只被 fulfillment 调用（ArchUnit：channel-logistics 只被 fulfillment、user 与 web-hook 依赖）。
 * 渠道内部按 provider 与能力路由到 {@link LogisticsProvider} 实现（一期 easypost；开发期为本地模拟服务，用户决定 #1）。
 * 写请求透传幂等键（package.idempotency_key），每次外部调用写 logistics_outbound_call_log（只存请求摘要，不存完整个人信息）。
 *
 * <p>地址校验不在本接口：沿用迭代 1 的 {@link AddressVerifier}（用户与履约共用，变更 iteration-3 #12）。
 */
public interface ChannelLogisticsApi {

    /**
     * 当前物流提供方（cn-#34、cn-#126）：新打的单、新订阅的轨迹、预计送达都用它。后台可切换（运行参数 {@code logistics.current-provider}），
     * 没选过或选的已不在本部署启用列表时用 {@link #defaultProvider()}。提供方暂时不可用不会自动换另一家。
     */
    default String siteProvider() {
        return "easypost";
    }

    /** 部署缺省的提供方：{@code shop.channel.logistics.providers} 的第一个，不受后台切换影响；没有记录提供方的旧包裹按它处理。 */
    default String defaultProvider() {
        return "easypost";
    }

    /**
     * 用这个幂等键买面单时该走哪个提供方：同一个键在别的提供方已经买到，或上次请求结果未知（超时、进程中断），仍走那个提供方，
     * 免得切换后重复下单；其余走 {@link #siteProvider()}。
     */
    default String purchaseProvider(String idempotencyKey) {
        return siteProvider();
    }

    /** 本部署启用的提供方，供后台选择当前提供方；展示与保存校验用同一结果。 */
    default List<ProviderOption> providerOptions() {
        return List.of();
    }

    /**
     * @param current 是当前提供方
     * @param unavailable 不能选的原因，能选为空
     */
    record ProviderOption(String code, boolean current, ProviderUnavailable unavailable) {}

    /** 不能设为当前提供方的原因。 */
    enum ProviderUnavailable {
        /** 还不能打单、退货打单、作废或查轨迹。 */
        MISSING_CAPABILITY,
        /** 接入包没加载，或连接凭证不全。 */
        NOT_READY
    }

    /** 提供方能否询价（声明 RATE）；不能询价的（快递鸟）按发货规则直接购买，运费按月结账单。未启用的提供方按不支持拒绝。 */
    default boolean quotes(String provider) {
        return true;
    }

    /** 按包裹尺寸重量询价；draft.options 带签名、保价、危险品、PO Box；无可用服务返回空列表。 */
    List<RateQuote> quote(String provider, ShipmentDraft draft);

    /**
     * 购买面单（正向或退货）：返回运单号、面单地址、实际费用；购买后渠道自动订阅轨迹。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_UNAVAILABLE（超时 / 熔断）、CHANNEL_LOGISTICS_LABEL_REJECTED（地址、余额、承运商拒收，details 带原因）
     */
    CreateShipmentResult createShipment(String provider, CreateShipmentCommand cmd);

    /** 作废面单并申请退费；结果可能异步（SUBMITTED），最终结果经 ChannelVoidResultEvent 回传。 */
    VoidResult voidShipment(String provider, String providerShipmentId);

    /** 订阅非本平台购买的运单（买家自寄退货、商家配送）；幂等。 */
    void subscribeTracking(String provider, String carrierCode, String trackingNo);

    /** 兜底轮询（每 6 小时对超过 24 小时无更新的包裹）：只返回标准化轨迹，不发布事件。 */
    List<TrackingEvent> queryTracking(String provider, String carrierCode, String trackingNo);

    /**
     * 同 {@link #subscribeTracking(String, String, String)}，带寄件人或收件人手机号后四位（物流契约 1.2，cn-#49：顺丰查轨迹要）；
     * 不是 4 位数字按没有处理，只传后四位、不记日志。
     */
    default void subscribeTracking(String provider, String carrierCode, String trackingNo, String phoneLast4) {
        subscribeTracking(provider, carrierCode, trackingNo);
    }

    /** 同 {@link #queryTracking(String, String, String)}，带手机号后四位（契约 1.2，cn-#49）。 */
    default List<TrackingEvent> queryTracking(
            String provider, String carrierCode, String trackingNo, String phoneLast4) {
        return queryTracking(provider, carrierCode, trackingNo);
    }

    /** 提供方能否查预计送达（声明 DELIVERY_TIME，cn-#126）：快递鸟、EasyPost 不能，顺丰能；不能的由履约按自己的时效表估算。未启用的提供方按不支持拒绝。 */
    default boolean estimatesDeliveryTime(String provider) {
        return false;
    }

    /**
     * 预计送达（cn-#126）；提供方没有这项能力或没有结果时为空。买家在等页面：短超时、经熔断，调用方要自己缓存并准备回退。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_UNAVAILABLE（超时 / 熔断 / 应答无法识别）
     */
    default Optional<DeliveryTimeView> estimateDeliveryTime(String provider, DeliveryTimeQuery query) {
        return Optional.empty();
    }

    /** 提供方能否查实际运费（声明 SHIPPING_COST，cn-#126）：顺丰能，快递鸟、EasyPost 不能。未启用的提供方按不支持拒绝。 */
    default boolean reportsShippingCost(String provider) {
        return false;
    }

    /**
     * 按运单号查承运商已出账的实际运费（cn-#126）；提供方没有这项能力、还没有计费时为空。{@code provider} 是打这张面单的提供方。后台任务用。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_UNAVAILABLE
     */
    default Optional<ShippingCostView> queryShippingCost(String provider, String carrierCode, String trackingNo) {
        return Optional.empty();
    }

    /**
     * 只到城市，不带详细地址。省市为行政区划标准名称，直辖市两项都是“北京市”这样的名称。
     *
     * @param pickupAt 预计揽收时间
     * @param weightOz 重量（盎司），可空
     */
    record DeliveryTimeQuery(
            String fromProvince,
            String fromCity,
            String toProvince,
            String toCity,
            Instant pickupAt,
            BigDecimal weightOz) {}

    /** @param carrierCode 平台标准承运商码（SF） */
    record DeliveryTimeView(String carrierCode, Instant earliest, Instant latest) {}

    /**
     * @param total 寄件方承担的合计
     * @param chargedWeightOz 计费重量（盎司），可空
     */
    record ShippingCostView(String carrierCode, String trackingNo, Money total, BigDecimal chargedWeightOz) {}

    /** 每日交接单（USPS ScanForm / UPS 揽收预约）。 */
    HandoverResult createHandover(String provider, List<String> providerShipmentIds);

    /**
     * 服务端下载面单文件（合并打印面单，切片 1 追加，变更 iteration-3 #45）：面单含收件地址，只返回字节，不落公开存储。
     *
     * @throws com.yuanyuan.common.BizException CHANNEL_LOGISTICS_UNAVAILABLE
     */
    byte[] fetchLabel(String provider, String labelUrl);

    /**
     * 地址（含明文个人信息：只用于渠道请求，不得写日志、事件；toString 已掩码）。
     *
     * @param residential 住宅地址（UPS 住宅附加费、USPS 轻件优先），未知为空
     */
    record PostalAddress(
            String name,
            String company,
            String street1,
            String street2,
            String city,
            String state,
            String zip,
            String country,
            String phone,
            String email,
            Boolean residential,
            String district,
            String regionCode) {

        /** 美国地址的形状（中国站之前的 11 参）：区县与区划代码为空（中国站设计 §5.5，变更 cn-#24）。 */
        public PostalAddress(
                String name,
                String company,
                String street1,
                String street2,
                String city,
                String state,
                String zip,
                String country,
                String phone,
                String email,
                Boolean residential) {
            this(name, company, street1, street2, city, state, zip, country, phone, email, residential, null, null);
        }

        @Override
        public String toString() {
            return "PostalAddress[name=***, street1=***, city=***, state=" + state + ", zip3="
                    + (zip == null || zip.length() < 3 ? "***" : zip.substring(0, 3)) + ", country=" + country + "]";
        }
    }

    /** 重量盎司、尺寸英寸。 */
    record Parcel(
            BigDecimal weightOz, BigDecimal lengthIn, BigDecimal widthIn, BigDecimal heightIn, String packagingCode) {}

    /**
     * @param signature 订单行价值 ≥ $500
     * @param insuranceAmount 包裹价值 > $100 时为申报价值，否则为空
     * @param hazmatClass 如 LITHIUM_ION_CONTAINED，无为空
     * @param labelRemark 面单备注（配送备注，按承运商限长截断）
     * @param courierPickup 下单时通知快递员上门取件（契约 1.3，cn-#119）；不支持的提供方忽略
     * @param goodsName 面单上的托寄物名称（契约 1.5，cn-#162）；为空时用提供方的缺省名称
     */
    record ShipmentOptions(
            boolean signature,
            Money insuranceAmount,
            String hazmatClass,
            boolean poBox,
            String labelRemark,
            boolean courierPickup,
            String goodsName) {

        /** 不带托寄物名称：用提供方的缺省名称。 */
        public ShipmentOptions(
                boolean signature,
                Money insuranceAmount,
                String hazmatClass,
                boolean poBox,
                String labelRemark,
                boolean courierPickup) {
            this(signature, insuranceAmount, hazmatClass, poBox, labelRemark, courierPickup, null);
        }

        public ShipmentOptions(
                boolean signature, Money insuranceAmount, String hazmatClass, boolean poBox, String labelRemark) {
            this(signature, insuranceAmount, hazmatClass, poBox, labelRemark, false, null);
        }
    }

    /** @param candidateServices 如 USPS:GroundAdvantage、UPS:Ground；为空表示不限 */
    record ShipmentDraft(
            PostalAddress from,
            PostalAddress to,
            Parcel parcel,
            ShipmentDirection direction,
            List<String> candidateServices,
            ShipmentOptions options) {}

    record RateQuote(String rateId, String carrierCode, String serviceLevel, Money rate, Integer estDays) {}

    /**
     * @param labelFormat PDF / ZPL（4×6）
     * @param reference 发货单号或售后单号
     */
    record CreateShipmentCommand(
            String idempotencyKey, ShipmentDraft draft, String rateId, String labelFormat, String reference) {}

    /** @param qrCodeUrl 退货面单的免打印二维码（承运商支持时） */
    record CreateShipmentResult(
            String providerShipmentId,
            String carrierCode,
            String serviceLevel,
            String trackingNo,
            String labelUrl,
            String labelFormat,
            String qrCodeUrl,
            Money postage) {}

    record VoidResult(VoidStatus status, String message) {}

    /**
     * 标准化轨迹。location 只到城市与州；zip 为轨迹点邮编（退货签收地校验、INR 签收邮编核对）。
     *
     * @param signatureObtained / deliveryPhotoAvailable 仅签收事件，渠道回传的布尔事实（不含签收人姓名）
     */
    record TrackingEvent(
            String carrierCode,
            String trackingNo,
            Instant eventTime,
            StandardTrackStatus stdStatus,
            String rawCode,
            String description,
            String location,
            String zip,
            boolean signatureObtained,
            boolean deliveryPhotoAvailable) {}

    record HandoverResult(String providerHandoverId, String documentUrl) {}
}
