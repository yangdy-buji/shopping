package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/**
 * 履约内部接口（履约“服务接口（Java）”FulfillmentApi）：一期进程内调用。迭代 2 只提供交易计价与结算页需要的纯计算：
 * calculateFreight（计价 ORDER_PROMOTION / FREIGHT 步骤）与 estimateDelivery（结算页预计送达）。
 * 迭代 3 契约追加（default 方法，实现随切片 1 履约 / 切片 3 售后联调）：地址校验、建履约单 fulfill（由交易在支付成功推进时调用，变更 iteration-3 #10）、
 * 发货单与包裹查询、改地址 checkAddressModifiable / updateReceiver、售后协作（拦截、暂停 / 恢复自动打单、补发、退货面单、买家自寄跟踪、理赔回填）。
 * 虚拟商品 quoteRefund / freezeForRefund / revoke / unfreeze 与订阅钩子随虚拟商品与二期加入；上门服务 ServiceAppointmentApi 随服务类商品（迭代 6）加入（变更 iteration-3 #35）。
 */
public interface FulfillmentApi {

    /**
     * 基础运费（纯计算，无副作用）：交易按“卖家 + 配送方 + 配送方式”各组一个 FreightQuery 一次批量调用，运费由交易按重量分摊到各拆单分组
     * （多仓拆单不重复收费）。不在配送范围时 deliverable = false。按 queryKey 回填结果，顺序与入参一致。
     */
    List<FreightQuote> calculateFreight(List<FreightQuery> queries);

    /** 预计送达：入参为库存 previewSourcing / sourceAndLock 返回的仓库（截单时间、备货天数、时区），多仓取最晚。 */
    DeliveryEstimate estimateDelivery(EstimateDeliveryQuery query);

    /**
     * @param offerId 运费模板按 offer 指定（offer.freight_template_id），为空用卖家默认模板
     * @param weightOz 由产品 weight_lb × 16 换算；调用方也可只传 weightLb，换算在履约入口完成
     */
    record FreightLine(
            long offerId, Quantity quantity, BigDecimal weightOz, BigDecimal weightLb, Long freightTemplateId) {}

    /**
     * @param queryKey 调用方的组键（如 sellerId:deliveryBy:serviceLevel），结果按它回填（设计只有 sellerId，同一卖家多组时无法对应，变更 #15）
     * @param deliveryBy PLATFORM（平台配送运费模板）/ SELLER（商家运费模板）
     * @param serviceLevel STANDARD / EXPEDITED
     * @param shipToRegionCode 中国站收货地址的 6 位行政区划代码，按前两位匹配 PROVINCE 规则（中国站 C3-3c，cn-#35）；美国站为空
     */
    record FreightQuery(
            String queryKey,
            long sellerId,
            DeliveryBy deliveryBy,
            String shipToState,
            String shipToZip,
            String serviceLevel,
            List<FreightLine> lines,
            String shipToRegionCode) {

        public FreightQuery(
                String queryKey,
                long sellerId,
                DeliveryBy deliveryBy,
                String shipToState,
                String shipToZip,
                String serviceLevel,
                List<FreightLine> lines) {
            this(queryKey, sellerId, deliveryBy, shipToState, shipToZip, serviceLevel, lines, null);
        }
    }

    /**
     * @param undeliverableReason 面向买家的英文提示（如 "This item can't be shipped to AK."），由 {@code undeliverableText} 按英文资源渲染，
     *     保留给只认英文的调用方（交易计价当前原样转述）
     * @param undeliverableCode 不可配送原因码（可配送为 null；旧构造器为 null）
     * @param undeliverableText 文案 key（{@code price.warning.UNDELIVERABLE.<variant>}）与参数，调用方按请求 Locale 解析
     *     （提示文案 I18N 第二阶段 Y 组，变更 iteration-4 #272）
     */
    record FreightQuote(
            String queryKey,
            long sellerId,
            boolean deliverable,
            Money freight,
            String undeliverableReason,
            UndeliverableReason undeliverableCode,
            MessageText undeliverableText) {

        /** 旧形态（只有英文文案，无原因码）。 */
        public FreightQuote(
                String queryKey, long sellerId, boolean deliverable, Money freight, String undeliverableReason) {
            this(queryKey, sellerId, deliverable, freight, undeliverableReason, null, null);
        }

        /** 不可配送：英文文案由资源渲染，与原因码、key 一起返回。 */
        public static FreightQuote undeliverable(
                String queryKey, long sellerId, UndeliverableReason code, MessageText text) {
            String english = DefaultMessages.find(text).orElse(null);
            return new FreightQuote(queryKey, sellerId, false, Money.zero(SiteContext.currency()), english, code, text);
        }
    }

    /**
     * 运费不可配送原因码。文案 key 为 {@code price.warning.UNDELIVERABLE.<variant>}（交易计价警告 UNDELIVERABLE 的变体，
     * 见 i18n-plan.md §2.2），参数不含个人信息（服务级别、州代码）。
     */
    enum UndeliverableReason {
        /** 卖家没有可用的运费模板。 */
        NO_FREIGHT_TEMPLATE,
        /** 模板没有该服务级别的规则；参数：服务级别（小写）。 */
        SERVICE_LEVEL_UNAVAILABLE,
        /** 命中不配送规则；参数：收货州（未知时用无参文案）。 */
        REGION_RESTRICTED;

        /** 该原因的文案 key 与参数。 */
        public MessageText text(String arg) {
            return switch (this) {
                case NO_FREIGHT_TEMPLATE -> MessageText.of("price.warning.UNDELIVERABLE.noTemplate");
                case SERVICE_LEVEL_UNAVAILABLE -> MessageText.of("price.warning.UNDELIVERABLE.serviceLevel", arg);
                case REGION_RESTRICTED ->
                    arg == null
                            ? MessageText.of("price.warning.UNDELIVERABLE.regionUnknown")
                            : MessageText.of("price.warning.UNDELIVERABLE.region", arg);
            };
        }
    }

    /**
     * @param carrierEstimate 由平台自营仓发货、可以用承运商给的预计送达（cn-#126，只在中国站生效）；旧构造器为 false，按仓到省份时效
     * @param weightLb 本次从该仓发出的重量（磅），只用于向承运商查时效，可空
     */
    record EstimateWarehouse(
            long warehouseId,
            String originZip,
            String timezone,
            LocalTime cutoffTime,
            int handlingDays,
            boolean carrierEstimate,
            BigDecimal weightLb) {
        public EstimateWarehouse(
                long warehouseId, String originZip, String timezone, LocalTime cutoffTime, int handlingDays) {
            this(warehouseId, originZip, timezone, cutoffTime, handlingDays, false, null);
        }
    }

    /**
     * @param shipToRegionCode 中国站收货地址的行政区划代码（至少前两位），按“仓到省份时效”估算（cn-#99）；美国站为空、按邮编分区估算
     */
    record EstimateDeliveryQuery(
            List<EstimateWarehouse> warehouses,
            String shipToZip,
            String serviceLevel,
            Instant orderTime,
            String shipToRegionCode) {

        public EstimateDeliveryQuery(
                List<EstimateWarehouse> warehouses, String shipToZip, String serviceLevel, Instant orderTime) {
            this(warehouses, shipToZip, serviceLevel, orderTime, null);
        }
    }

    /**
     * 日期按收货地业务日；beforeCutoff 表示今天还赶得上截单。
     *
     * @param carrierCode 日期全部来自承运商时为它的标准码（SF，cn-#126），页面据此显示承运商名称；按平台时效表估算时为空
     */
    record DeliveryEstimate(
            LocalDate shipBy, LocalDate earliest, LocalDate latest, boolean beforeCutoff, String carrierCode) {
        public DeliveryEstimate(LocalDate shipBy, LocalDate earliest, LocalDate latest, boolean beforeCutoff) {
            this(shipBy, earliest, latest, beforeCutoff, null);
        }
    }

    // ---------------- 迭代 3 追加 ----------------

    private static UnsupportedOperationException notYet() {
        return new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** 地址校验（交易下单、改地址预览）：经 channel-logistics 地址校验返回标准化建议与分类；渠道不可用时 deliverable = true 且 messages 提示自行核对。 */
    default AddressCheckView verifyAddress(PostalAddressDto address) {
        throw notYet();
    }

    /**
     * 建履约单（实物：按库存 getAllocations(orderNo) 每仓一张发货单；auto_label_at = paidAt + 冷静期；商家配送为 PENDING_SELLER_SHIP）。
     * 由交易在支付成功推进（PaySucceeded → WAIT_SHIP）的同一事务内调用——设计写“履约订阅 OrderPaid 再调交易 getOrderForFulfillment”，
     * 但履约 → 交易会与交易 → 履约形成依赖环，且收件信息不能进事件（变更 #10）。幂等键 (orderNo, periodNo, fulfillmentType)，重复调用返回已建结果。
     */
    default FulfillmentView fulfill(FulfillCommand cmd) {
        throw notYet();
    }

    /** 子单的发货单（含行与已发数量），供售后、客服侧栏与管理后台订单详情；无发货单返回空。 */
    default List<DeliveryView> listDeliveries(String orderNo) {
        throw notYet();
    }

    /** 子单的包裹（正向与退货，含最新轨迹与签收证明），供售后 INR 判定、客服侧栏与订单详情；无包裹返回空（变更 #14）。 */
    default List<PackageView> listPackages(String orderNo) {
        throw notYet();
    }

    /** 全部发货单为 PENDING_LABEL / LABELED（可作废重打）/ PENDING_SELLER_SHIP 时为 true。 */
    default boolean checkAddressModifiable(String orderNo) {
        throw notYet();
    }

    /**
     * 交易改地址：发货单以 PENDING_LABEL / LABELED / PENDING_SELLER_SHIP 且 address_version = expectedVersion 为条件更新收件信息；
     * LABELED 时作废面单并按新地址重新打单；商家配送通知商家；riskHold = true 时加风控暂停。任一发货单已出库返回 failReason = OUTBOUND。
     * 回滚用同一接口（旧地址、旧版本作为新版本）。幂等键 changeNo + deliveryNo。
     */
    default UpdateReceiverResult updateReceiver(UpdateReceiverCommand cmd) {
        throw notYet();
    }

    /**
     * 按行拦截未出库商品（售后未发货仅退款、冷静期取消、欺诈预警取消、FTC 超期取消共用）：仍在仓内、未挂交接批次的行即成功，
     * 已买面单同时提交作废；结果在调用内同步确定并立即发 InterceptResult（按行）。商家配送直接扣减发货单行。幂等键 aftersaleNo。
     */
    default InterceptResultView interceptDelivery(InterceptCommand cmd) {
        throw notYet();
    }

    /** 售后对未出库行建单时暂停自动打单（delivery_order.aftersale_hold = aftersaleNo），履约不反查售后；幂等。 */
    default void holdDelivery(String aftersaleNo, String orderNo, List<Long> itemIds) {
        throw notYet();
    }

    /** 售后关闭 / 驳回 / 退款完成后恢复；只解除同一 aftersaleNo 的暂停；幂等。 */
    default void releaseDelivery(String aftersaleNo, String orderNo) {
        throw notYet();
    }

    /** 补发：建 delivery_type = RESHIP 的发货单（分配来自库存 deductForReship），出库后发 ReshipDeliveryShipped。幂等键 aftersaleNo。 */
    default ReshipView createReshipDelivery(ReshipCommand cmd) {
        throw notYet();
    }

    /**
     * 退货面单（direction = RETURN，按 shipping_rule 选服务）：返回面单与二维码地址、费用；chargeBuyer = 买家责任（面单费由售后从退款扣）。
     * 发 ShippingLabelCharged（aftersaleNo）。幂等键 aftersaleNo。
     */
    default ReturnLabelView createReturnLabel(CreateReturnLabelCommand cmd) {
        throw notYet();
    }

    /** 买家自寄：按运单号订阅轨迹，首扫发 ReturnShipmentScanned、签收发 ReturnShipmentSigned；幂等键 aftersaleNo。 */
    default void trackReturn(TrackReturnCommand cmd) {
        throw notYet();
    }

    /** 售后关闭时同步调用：作废未使用的退货面单并申请退费（结果异步，退费发 ShippingLabelCharged VOID_REFUND）；无面单或已扫描时忽略。 */
    default void voidReturnLabel(String aftersaleNo) {
        throw notYet();
    }

    /** 客服回填丢件 / 破损理赔结果（claimStatus FILED / PAID / DENIED）。 */
    default void recordClaim(ClaimCommand cmd) {
        throw notYet();
    }

    /**
     * 收件地址（含明文个人信息：只用于履约与本人展示，不得写日志、事件；toString 已掩码）。
     *
     * @param country 美国站 US；中国站 CN（设计 §5.5，变更 cn-#6、cn-#24：state 为省级名称，district 区县，regionCode 6 位行政区划代码，
     *     美国站两者为空）
     * @param longitude 买家标的地图位置（gcj02，cn-#170），即时配送给骑手用；没标为空
     */
    record PostalAddressDto(
            String name,
            String company,
            String street1,
            String street2,
            String city,
            String state,
            String zip,
            String country,
            String phone,
            String district,
            String regionCode,
            BigDecimal longitude,
            BigDecimal latitude) {

        /** 没有地图位置的地址。 */
        public PostalAddressDto(
                String name,
                String company,
                String street1,
                String street2,
                String city,
                String state,
                String zip,
                String country,
                String phone,
                String district,
                String regionCode) {
            this(name, company, street1, street2, city, state, zip, country, phone, district, regionCode, null, null);
        }

        /** 美国地址的形状（中国站之前的 9 参）：区县与区划代码为空。 */
        public PostalAddressDto(
                String name,
                String company,
                String street1,
                String street2,
                String city,
                String state,
                String zip,
                String country,
                String phone) {
            this(name, company, street1, street2, city, state, zip, country, phone, null, null);
        }

        @Override
        public String toString() {
            return "PostalAddressDto[name=***, street1=***, city=***, state=" + state + ", zip3="
                    + (zip == null || zip.length() < 3 ? "***" : zip.substring(0, 3)) + ", country=" + country + "]";
        }
    }

    /** @param messages 面向买家的英文提示 */
    record AddressCheckView(
            boolean deliverable,
            PostalAddressDto standardized,
            boolean poBox,
            boolean military,
            Boolean residential,
            List<String> messages) {}

    /**
     * 建履约单命令（设计 FulfillCommand 去掉 JsonNode / TagValue：一期标签未启用；追加 deliveryBy、addressVersion；行追加 title、weightLb、hazmatClass——
     * 履约不能调用商品，打单估重与危险品过滤只能由交易从 offer 快照带入，变更 #11）。
     *
     * @param fulfillmentType PHYSICAL（迭代 3 只处理实物）
     * @param deliveryBy PLATFORM / SELLER
     * @param buyerEmail / buyerPhone 明文个人信息，只用于渠道面单与通知，不进日志
     * @param orderExtAttrs 父单 + 子单参数快照（配送备注、礼物装箱单 plat.packing_slip），进拣货单与面单备注
     * @param bizCode 子单业务身份（交易 trade_order.biz_code，平台 SPI 计划 A5，变更 platform-spi #30），原样写入履约单、发货单与工单的履约单；
     *     只存储与传递，不参与任何判定；缺失归一为空串
     * @param pickup 到店自提的门店；快递为空
     */
    record FulfillCommand(
            String orderNo,
            String parentOrderNo,
            int periodNo,
            long sellerId,
            long buyerId,
            FulfillmentType fulfillmentType,
            DeliveryBy deliveryBy,
            List<FulfillmentLineDto> lines,
            String buyerEmail,
            String buyerPhone,
            PostalAddressDto shipTo,
            int addressVersion,
            Instant paidAt,
            Instant promisedShipBy,
            Instant promisedDeliveryLatest,
            Map<String, String> orderExtAttrs,
            String bizCode,
            PickupInfo pickup,
            InstantInfo instant) {

        /** 不是即时配送的订单。 */
        public FulfillCommand(
                String orderNo,
                String parentOrderNo,
                int periodNo,
                long sellerId,
                long buyerId,
                FulfillmentType fulfillmentType,
                DeliveryBy deliveryBy,
                List<FulfillmentLineDto> lines,
                String buyerEmail,
                String buyerPhone,
                PostalAddressDto shipTo,
                int addressVersion,
                Instant paidAt,
                Instant promisedShipBy,
                Instant promisedDeliveryLatest,
                Map<String, String> orderExtAttrs,
                String bizCode,
                PickupInfo pickup) {
            this(
                    orderNo,
                    parentOrderNo,
                    periodNo,
                    sellerId,
                    buyerId,
                    fulfillmentType,
                    deliveryBy,
                    lines,
                    buyerEmail,
                    buyerPhone,
                    shipTo,
                    addressVersion,
                    paidAt,
                    promisedShipBy,
                    promisedDeliveryLatest,
                    orderExtAttrs,
                    bizCode,
                    pickup,
                    null);
        }

        public FulfillCommand {
            bizCode = bizCode == null ? "" : bizCode;
        }

        @Override
        public String toString() {
            return "FulfillCommand[orderNo=" + orderNo + ", sellerId=" + sellerId + ", bizCode=" + bizCode
                    + ", deliveryBy=" + deliveryBy
                    + ", lines=" + (lines == null ? 0 : lines.size()) + ", shipTo=" + shipTo + "]";
        }
    }

    /** 到店自提的门店（变更 cn-#144）；shipTo 为取货人与门店地址。 */
    record PickupInfo(long storeId, String storeName) {}

    /** 同城即时配送的门店与下单时的距离、预计送出时间（变更 cn-#170）；shipTo 须带地图位置。 */
    record InstantInfo(long storeId, String storeName, Integer distanceMeters, Instant readyAt) {}

    /** 服务行的下单快照（履约不回查商品）。 */
    record ServiceLineDto(String serviceType, java.util.Set<String> requiredLicenses, String slotHoldNo) {}

    /**
     * @param itemType GOODS / GIFT / SERVICE
     * @param weightLb 产品重量（磅），缺失时进人工打单队列（MISSING_WEIGHT）
     * @param hazmatClass 危险品等级（LIMITED_QUANTITY / LITHIUM_ION_CONTAINED …），无为空
     * @param service 仅 SERVICE 行：服务类型、所需资质与下单时占用的时段（迭代 6 切片 6A）
     */
    record FulfillmentLineDto(
            long itemId,
            long offerId,
            long productId,
            String itemType,
            Long parentItemId,
            String title,
            Quantity quantity,
            Money payAmount,
            BigDecimal weightLb,
            String hazmatClass,
            Map<String, String> extAttrs,
            Map<String, Object> fulfillmentConfig,
            ServiceLineDto service) {

        /** 追加 service 前的构造器。 */
        public FulfillmentLineDto(
                long itemId,
                long offerId,
                long productId,
                String itemType,
                Long parentItemId,
                String title,
                Quantity quantity,
                Money payAmount,
                BigDecimal weightLb,
                String hazmatClass,
                Map<String, String> extAttrs,
                Map<String, Object> fulfillmentConfig) {
            this(
                    itemId,
                    offerId,
                    productId,
                    itemType,
                    parentItemId,
                    title,
                    quantity,
                    payAmount,
                    weightLb,
                    hazmatClass,
                    extAttrs,
                    fulfillmentConfig,
                    null);
        }

        /** 追加 fulfillmentConfig 前的构造器（实物行不需要履约配置）。 */
        public FulfillmentLineDto(
                long itemId,
                long offerId,
                long productId,
                String itemType,
                Long parentItemId,
                String title,
                Quantity quantity,
                Money payAmount,
                BigDecimal weightLb,
                String hazmatClass,
                Map<String, String> extAttrs) {
            this(
                    itemId,
                    offerId,
                    productId,
                    itemType,
                    parentItemId,
                    title,
                    quantity,
                    payAmount,
                    weightLb,
                    hazmatClass,
                    extAttrs,
                    null);
        }
    }

    /** @param status PENDING / IN_PROGRESS / FULFILLED / FAILED */
    record FulfillmentView(
            String fulfillmentNo,
            String orderNo,
            int periodNo,
            FulfillmentType type,
            String status,
            List<String> deliveryNos) {}

    record DeliveryItemView(long itemId, long offerId, long productId, Quantity quantity, Quantity shippedQuantity) {}

    /**
     * @param deliveryType NORMAL / RESHIP
     * @param aftersaleHold 非空 = 被该售后单暂停自动打单
     */
    record DeliveryView(
            String deliveryNo,
            String orderNo,
            long sellerId,
            long warehouseId,
            DeliveryBy deliveryBy,
            String deliveryType,
            DeliveryStatus status,
            LabelFailReason labelFailReason,
            String aftersaleHold,
            boolean riskHold,
            int addressVersion,
            Instant promisedShipBy,
            Instant currentShipBy,
            DelayConsent delayConsent,
            Instant shippedAt,
            Instant deliveredAt,
            List<DeliveryItemView> items) {}

    record PackageItemView(long itemId, Quantity quantity) {}

    /**
     * 包裹视图。签收证明用于售后 INR 判定（核对签名、承运商投递照片、签收邮编与收货邮编一致）：deliveredZip 来自轨迹的签收地邮编，
     * signatureObtained / deliveryPhotoAvailable 为渠道回传的布尔事实，不含签收人姓名（变更 #14）。
     *
     * @param bizNo 正向为发货单号，退货为售后单号
     * @param latestEvent 最新一条轨迹描述
     */
    record PackageView(
            String packageNo,
            Direction direction,
            String bizNo,
            String carrierCode,
            String serviceLevel,
            String trackingNo,
            PackageStatus status,
            TrackStatus trackStatus,
            String latestEvent,
            Instant outboundAt,
            Instant pickedUpAt,
            Instant deliveredAt,
            String deliveredZip,
            boolean signatureRequired,
            boolean signatureObtained,
            boolean deliveryPhotoAvailable,
            List<PackageItemView> items) {}

    /**
     * @param shipTo 新收件人
     * @param riskHold 风控原因码 MANUAL_REVIEW 时为 true：改地址后发货单加风控暂停，人工审核后解除
     */
    record UpdateReceiverCommand(
            String changeNo,
            String orderNo,
            PostalAddressDto shipTo,
            int expectedVersion,
            int newVersion,
            boolean riskHold) {}

    /**
     * @param failReason OUTBOUND / VERSION_MISMATCH / UNDELIVERABLE / SUPPLIER_SUBMITTED（直发：采购单已提交给供应商且不支持提交后改址，
     *     平台 SPI S6）；成功为空
     */
    record UpdateReceiverResult(boolean success, String failReason, List<String> relabeledDeliveryNos) {}

    record InterceptLine(long itemId, Quantity quantity) {}

    record InterceptCommand(String aftersaleNo, String orderNo, List<InterceptLine> lines) {}

    /** @param reason 失败原因：OUTBOUND（已出库或已挂交接批次）/ NOT_FOUND */
    record InterceptLineResult(long itemId, Quantity requested, Quantity intercepted, boolean success, String reason) {}

    /**
     * @param pending 结果待外部确认时为 true（直发：采购单已提交给供应商，供应链回报后发 InterceptResult，平台 SPI S6；
     *     3PL 等 WMS 回执同理），最终结果以 InterceptResult 事件为准；自营仓恒为 false
     */
    record InterceptResultView(boolean pending, List<InterceptLineResult> lines, List<String> voidedPackageNos) {}

    /** 来自库存 deductForReship 的分配结果。 */
    record ReshipAllocation(long itemId, long warehouseId, Quantity quantity) {}

    /** @param shipTo 为空时用原发货单收件信息 */
    record ReshipCommand(
            String aftersaleNo, String orderNo, List<ReshipAllocation> allocations, PostalAddressDto shipTo) {}

    record ReshipView(String aftersaleNo, List<String> deliveryNos) {}

    record ReturnLineDto(long itemId, Quantity quantity) {}

    /** @param pickupFrom 上门取件地址；为空用原收货地址，自提订单必填（原收货地址是门店，cn-#144） */
    record CreateReturnLabelCommand(
            String aftersaleNo,
            String orderNo,
            long returnWarehouseId,
            List<ReturnLineDto> lines,
            boolean chargeBuyer,
            PostalAddressDto pickupFrom) {

        /** 从原收货地址取件。 */
        public CreateReturnLabelCommand(
                String aftersaleNo, String orderNo, long warehouseId, List<ReturnLineDto> lines, boolean chargeBuyer) {
            this(aftersaleNo, orderNo, warehouseId, lines, chargeBuyer, null);
        }
    }

    /** @param qrCodeUrl 承运商支持免打印二维码时非空 */
    record ReturnLabelView(
            String packageNo,
            String carrierCode,
            String trackingNo,
            String labelUrl,
            String qrCodeUrl,
            Money fee,
            Instant expiresAt) {}

    /**
     * 买家自寄退货登记运单。
     *
     * @param bizCode 原子单业务身份（售后单上的 biz_code），写入退货包裹 package.biz_code，退货件事件从包裹取值；
     *     缺失为空串（平台 SPI A9，platform-spi #72）
     * @param orderNo 售后单的原子单号（可空，cn-#64）：没有预付面单的自寄件按它取原订单收货人手机号后四位订阅轨迹（顺丰要求），
     *     不改变包裹 order_no 记售后单号的约定（变更 #53）
     */
    record TrackReturnCommand(
            String aftersaleNo, String carrierCode, String trackingNo, String bizCode, String orderNo) {
        public TrackReturnCommand {
            bizCode = bizCode == null ? "" : bizCode;
        }
    }

    /** @param claimStatus FILED / PAID / DENIED */
    record ClaimCommand(String packageNo, String claimStatus, Money claimAmount, long operatorId) {}

    // ---------------- 迭代 5 切片 5A：虚拟商品（服务券、数字凭证；变更 iteration-5 #1–#29） ----------------

    /**
     * 虚拟商品可退金额（售后 apply 前展示，不冻结）。服务券按次折算：行实付 × 可退次数 ÷ 行总次数（向下取整到分），退该行最后剩余次数时
     * 取“行实付 − 已用次数折算 − 已退”消除尾差；凭证按份。refundable = false 时 block 给出原因，amount 仍为按事实可退的金额
     * （不可退商品、已查看凭证由客服审核后仍可强制退，见 {@link FreezeCommand#override}）。实物行返回 NOT_VIRTUAL。
     */
    default RefundQuoteView quoteRefund(QuoteRefundQuery query) {
        throw notYet();
    }

    /**
     * 退款前冻结权益：服务券把可退次数转入 frozen_uses（冻结期间不能核销），凭证标记退款中（不能查看）。返回实际冻结的结果（与 quote 同口径，
     * 在同一事务内按最新事实计算，避免 quote 与冻结之间被核销）。幂等键 aftersaleNo + itemId：重复调用返回原冻结结果。
     */
    default RefundQuoteView freezeForRefund(FreezeCommand cmd) {
        throw notYet();
    }

    /** 退款成功后撤销权益：冻结次数转入已退 / 凭证作废（库存池凭证标记作废）。幂等键 aftersaleNo。 */
    default void revoke(RevokeCommand cmd) {
        throw notYet();
    }

    /** 退款失败、售后关闭或驳回时解冻；没有冻结记录直接返回。幂等。 */
    default void unfreeze(String aftersaleNo) {
        throw notYet();
    }

    /** 虚拟子单的交付事实（交易完成 / 关单判定、售后、客服侧栏）；实物子单或未建履约单返回 null。 */
    default VirtualOrderState virtualState(String orderNo) {
        throw notYet();
    }

    /** 凭证池可用数（结算校验与商品页）：按 offerId 返回 AVAILABLE 条数；不在池中的 offer 返回 0。 */
    default Map<Long, Integer> credentialAvailability(List<Long> offerIds) {
        throw notYet();
    }

    /**
     * 虚拟商品售后参数（专题“虚拟商品与租赁”RefundAsk）：quantity = 退几份（凭证）；uses = 服务券退几次，为空表示该行全部剩余。
     */
    record RefundAsk(Quantity quantity, Integer uses) {
        public static RefundAsk allRemaining() {
            return new RefundAsk(null, null);
        }
    }

    record QuoteRefundQuery(String orderNo, long itemId, RefundAsk ask) {}

    /** 不可退原因（文案 key {@code FUL_REFUND_NOT_ALLOWED.<名称>}）。 */
    enum RefundBlock {
        /** 实物行：按实物售后规则处理。 */
        NOT_VIRTUAL,
        /** 尚未发券 / 发放（未交付，按未发货取消处理）。 */
        NOT_ISSUED,
        /** 商品配置为不可退。 */
        NON_REFUNDABLE,
        /** 凭证已查看：只在凭证无效时经客服核实后退。 */
        CREDENTIAL_VIEWED,
        /** 没有可退的次数 / 份数（已用完、已退或冻结中）。 */
        NOTHING_LEFT
    }

    /**
     * @param uses 本次可退（或已冻结）的服务券次数（凭证为 0）
     * @param quantity 本次可退（或已冻结）的凭证份数（服务券为 0：按次退款不计件，售后行数量记 0）
     * @param block refundable = false 的原因
     */
    record RefundQuoteView(
            boolean refundable, Money amount, int uses, Quantity quantity, RefundBlock block, FulfillmentType type) {}

    /** @param override 客服审核通过的强制退款：忽略 NON_REFUNDABLE / CREDENTIAL_VIEWED（仍不能超过事实可退） */
    record FreezeCommand(String aftersaleNo, String orderNo, long itemId, RefundAsk ask, boolean override) {}

    /** @param reason REFUNDED / CANCELLED / FRAUD */
    record RevokeCommand(String aftersaleNo, String orderNo, long itemId, String reason) {}

    /**
     * @param status 履约单状态 IN_PROGRESS / FULFILLED / FAILED / PARTIALLY_REVOKED / REVOKED
     * @param issued 已发券 / 已发放
     * @param valueDelivered 买家已获得价值（服务券有核销、凭证已查看或已随邮件明文发送）：之后全额退款不再关单
     * @param settled 全部权益已到终态（券用完 / 已退 / 过期结算完毕；凭证全部已查看或已作废），子单可完成
     * @param units 券张数或凭证份数
     * @param fulfilledAt 发放完成时间
     * @param autoCompleteDays 凭证发放后自动完成天数（服务券为 0）
     */
    record VirtualOrderState(
            String orderNo,
            FulfillmentType type,
            String status,
            boolean issued,
            boolean valueDelivered,
            boolean settled,
            int units,
            Instant fulfilledAt,
            int autoCompleteDays) {}
}
