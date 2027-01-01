package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.domain.ParcelEstimator;
import com.yuanyuan.fulfillment.domain.ShipRules;
import com.yuanyuan.fulfillment.domain.ShortNumbers;
import com.yuanyuan.fulfillment.infrastructure.CarrierMapper;
import com.yuanyuan.fulfillment.infrastructure.CarrierRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemMapper;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentSettingMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentSettingRow;
import com.yuanyuan.fulfillment.infrastructure.PackageItemMapper;
import com.yuanyuan.fulfillment.infrastructure.PackageItemRow;
import com.yuanyuan.fulfillment.infrastructure.PackageMapper;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.PackagingPresetMapper;
import com.yuanyuan.fulfillment.infrastructure.PackagingPresetRow;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressMapper;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressRow;
import com.yuanyuan.fulfillment.infrastructure.ShippingRuleMapper;
import com.yuanyuan.fulfillment.infrastructure.ShippingRuleRow;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 履约应用层共用：表访问、时间换算、收件人加解密、发货地址、设置与规则读取、事件发布。只在本模块内部使用。
 */
@Component
class FulfillmentStore {

    private static final Logger log = LoggerFactory.getLogger(FulfillmentStore.class);

    private static final SecureRandom RANDOM = new SecureRandom();

    /** 渠道缺省提供方（美国站）；站点提供方以渠道 {@link ChannelLogisticsApi#siteProvider()} 为准（cn-#34）。 */
    static final String DEFAULT_PROVIDER = "easypost";

    private ChannelLogisticsApi logistics;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void logistics(@Lazy ChannelLogisticsApi logistics) {
        this.logistics = logistics;
    }

    /** 当前物流提供方：之后新打的单、新订阅的轨迹走它（后台可切换，cn-#126）；已有包裹按自己记录的提供方。 */
    String provider() {
        String p = logistics == null ? null : logistics.siteProvider();
        return p == null || p.isBlank() ? DEFAULT_PROVIDER : p;
    }

    /** 本部署启用的提供方与能否设为当前提供方。 */
    List<SellerFulfillmentApi.LogisticsProviderView> logisticsProviders() {
        return logistics.providerOptions().stream()
                .map(o -> new SellerFulfillmentApi.LogisticsProviderView(
                        o.code(),
                        o.current(),
                        o.unavailable() == null,
                        o.unavailable() == null ? null : o.unavailable().name()))
                .toList();
    }

    /** 包裹记录的提供方；旧数据为空时按部署缺省的提供方，不随后台切换变化。 */
    String providerOf(String recorded) {
        if (recorded != null) {
            return recorded;
        }
        String p = logistics == null ? null : logistics.defaultProvider();
        return p == null || p.isBlank() ? DEFAULT_PROVIDER : p;
    }

    /** 查这个包裹的轨迹用哪个提供方：打单的提供方，没打单的用订阅时的提供方。 */
    String trackingProviderOf(PackageRow p) {
        return providerOf(p.provider != null ? p.provider : p.trackingProvider);
    }
    /**
     * 与订单无关的事件（服务方资质到期与暂停、凭证池告急）的业务身份：空串（平台 SPI A8，platform-spi #68）。
     * 具名常量而非字面量，便于守护测试区分“按口径留空”与漏传。
     */
    static final String NO_BIZ_CODE = "";
    /** 未出库完的发货单状态（可拦截、可改地址、计入超期与 FTC 延迟）；库里存字符串，按枚举名比较。 */
    static final Set<String> UNSHIPPED = names(
            DeliveryStatus.PENDING_LABEL,
            DeliveryStatus.PENDING_SELLER_SHIP,
            DeliveryStatus.LABELED,
            DeliveryStatus.PARTIALLY_SHIPPED);
    /**
     * 可拦截、可暂停的未出库状态（UNSHIPPED + 送装一体待提货；FTC 延迟与超期扫描只看 UNSHIPPED，送装一体的日期由买家选定）。
     * 与对外的 {@link DeliveryStatus#AWAITING_OUTBOUND} 同一来源（变更 iteration-5 #722）。
     */
    static final Set<String> INTERCEPTABLE = DeliveryStatus.awaitingOutboundNames();
    /** 已结束出库流程的发货单状态。 */
    static final Set<String> SETTLED = names(
            DeliveryStatus.SHIPPED, DeliveryStatus.DELIVERED, DeliveryStatus.INTERCEPTED, DeliveryStatus.CANCELLED);

    /**
     * 轨迹未终结的状态（除 DELIVERED、RETURN_TO_SENDER 外的全部，随枚举自动扩充）。包裹签收后 status 仍是 OUTBOUND，
     * 扫描未终结包裹（兜底轮询、丢件判定、代发签收兜底）一律写 {@code in("track_status", OPEN_TRACK)}：
     * 正向列举能走 (track_status, …) 索引只扫未终结包裹，{@code notIn} 会被优化器按主键或 status 扫完全部历史已签收包裹（全局 review，变更 iteration-5 #853）。
     */
    static final Set<String> OPEN_TRACK = Arrays.stream(TrackStatus.values())
            .filter(t -> t != TrackStatus.DELIVERED && t != TrackStatus.RETURN_TO_SENDER)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    static final JsonMapper JSON = JsonMapper.builder().build();

    final FulfillmentOrderMapper orders;
    final DeliveryOrderMapper deliveries;
    final DeliveryItemMapper deliveryItems;
    final PackageMapper packages;
    final PackageItemMapper packageItems;
    final FulfillmentSettingMapper settings;
    final ShippingRuleMapper rules;
    final PackagingPresetMapper presets;
    final CarrierMapper carriers;
    final ShipFromAddressMapper shipFrom;
    final WarehouseAdminApi warehouses;
    final ApplicationEventPublisher publisher;
    final IdGenerator ids;
    final Clock clock;
    final SysConfig config;
    private final SecretCipher cipher;

    FulfillmentStore(
            FulfillmentOrderMapper orders,
            DeliveryOrderMapper deliveries,
            DeliveryItemMapper deliveryItems,
            PackageMapper packages,
            PackageItemMapper packageItems,
            FulfillmentSettingMapper settings,
            ShippingRuleMapper rules,
            PackagingPresetMapper presets,
            CarrierMapper carriers,
            ShipFromAddressMapper shipFrom,
            WarehouseAdminApi warehouses,
            ApplicationEventPublisher publisher,
            IdGenerator ids,
            Clock clock,
            SysConfig config,
            @Lazy SecretCipher cipher) {
        this.orders = orders;
        this.deliveries = deliveries;
        this.deliveryItems = deliveryItems;
        this.packages = packages;
        this.packageItems = packageItems;
        this.settings = settings;
        this.rules = rules;
        this.presets = presets;
        this.carriers = carriers;
        this.shipFrom = shipFrom;
        this.warehouses = warehouses;
        this.publisher = publisher;
        this.ids = ids;
        this.clock = clock;
        this.config = config;
        this.cipher = cipher;
    }

    static Set<String> names(Enum<?>... values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.toUnmodifiableSet());
    }

    /** 正向包裹（package.direction = OUTBOUND）；退货包裹为 RETURN。 */
    static boolean outbound(PackageRow p) {
        return Direction.OUTBOUND.name().equals(p.direction);
    }

    // ---------------- 时间 ----------------

    Instant now() {
        return clock.instant();
    }

    LocalDateTime nowLdt() {
        return ldt(clock.instant());
    }

    static LocalDateTime ldt(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), com.yuanyuan.fulfillment.domain.DelayPolicy.BUSINESS_ZONE);
    }

    /** 新发货单号（DL + 站点业务日 + 6 位随机数字，变更 iteration-5 #1077）。 */
    String nextDeliveryNo() {
        return shortNo("DL", no -> deliveries.selectCount(new QueryWrapper<DeliveryOrderRow>().eq("delivery_no", no)));
    }

    /** 新包裹号（PK + 站点业务日 + 6 位随机数字，变更 iteration-5 #1077）。 */
    String nextPackageNo() {
        return shortNo("PK", no -> packages.selectCount(new QueryWrapper<PackageRow>().eq("package_no", no)));
    }

    private String shortNo(String prefix, ToLongFunction<String> count) {
        LocalDate day = LocalDate.ofInstant(clock.instant(), SiteContext.businessZone());
        return ShortNumbers.next(prefix, day, RANDOM::nextInt, no -> count.applyAsLong(no) > 0);
    }

    String no(String prefix) {
        return prefix + ids.nextId();
    }

    void publish(DomainEvent e) {
        publisher.publishEvent(e);
    }

    /**
     * 定时任务逐条处理：单条失败只记告警日志（只含单号，不含个人信息）并继续下一条，返回成功条数。
     * 扫表任务若整批中断，同一条坏数据每次都排在批次前面，后面的行永远处理不到、心跳也不记。
     */
    static <T> int eachIsolated(String job, List<T> rows, Function<T, String> key, Consumer<T> action) {
        int ok = 0;
        for (T row : rows) {
            try {
                action.accept(row);
                ok++;
            } catch (RuntimeException e) {
                log.warn("{} skipped a row after error: key={} error={}", job, key.apply(row), e.toString());
            }
        }
        return ok;
    }

    // ---------------- 读取 ----------------

    DeliveryOrderRow delivery(String deliveryNo) {
        DeliveryOrderRow d = deliveries.selectOne(new QueryWrapper<DeliveryOrderRow>().eq("delivery_no", deliveryNo));
        if (d == null) {
            throw new BizException(FulfillmentError.FUL_DELIVERY_NOT_FOUND);
        }
        return d;
    }

    /**
     * 锁住履约单行；汇总同一子单下多张发货单的进度前先拿这把锁，并发事务串行后才能看到彼此已提交的发货单状态。
     * 加锁顺序固定为“包裹 → 发货单 → 履约单”。履约单不存在时返回 null。
     */
    FulfillmentOrderRow fulfillmentForUpdate(String fulfillmentNo) {
        return orders.selectOne(new QueryWrapper<FulfillmentOrderRow>()
                .eq("fulfillment_no", fulfillmentNo)
                .last("FOR UPDATE"));
    }

    DeliveryOrderRow deliveryForUpdate(String deliveryNo) {
        DeliveryOrderRow d = deliveries.selectOne(new QueryWrapper<DeliveryOrderRow>()
                .eq("delivery_no", deliveryNo)
                .last("FOR UPDATE"));
        if (d == null) {
            throw new BizException(FulfillmentError.FUL_DELIVERY_NOT_FOUND);
        }
        return d;
    }

    DeliveryOrderRow ownedDelivery(long sellerId, String deliveryNo) {
        DeliveryOrderRow d = delivery(deliveryNo);
        if (d.sellerId != sellerId) {
            throw new BizException(FulfillmentError.FUL_DELIVERY_NOT_FOUND);
        }
        return d;
    }

    /** 按发货单号批量读取（定时任务每页一次，避免逐行查询）。 */
    Map<String, DeliveryOrderRow> deliveriesByNo(Collection<String> deliveryNos) {
        Map<String, DeliveryOrderRow> out = new LinkedHashMap<>();
        if (deliveryNos.isEmpty()) {
            return out;
        }
        deliveries
                .selectList(new QueryWrapper<DeliveryOrderRow>().in("delivery_no", deliveryNos))
                .forEach(d -> out.put(d.deliveryNo, d));
        return out;
    }

    /**
     * 子单的业务身份（平台 SPI A5）：取该子单任一履约单上的 biz_code（同一子单的履约单都取自同一 FulfillCommand）；
     * 供只有包裹在手的事件（退货面单、作废退费、运费调整）使用，履约不反查交易与售后。没有履约单返回空串。
     */
    String bizCodeOf(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return "";
        }
        FulfillmentOrderRow fo = orders.selectOne(new QueryWrapper<FulfillmentOrderRow>()
                .select("biz_code")
                .eq("order_no", orderNo)
                .orderByAsc("id")
                .last("LIMIT 1"));
        return fo == null || fo.bizCode == null ? "" : fo.bizCode;
    }

    /**
     * 发货单所属子单的业务身份（平台 SPI A8）：取发货单上的 biz_code；只查了部分列等原因为空时按子单回查履约单。
     * 供轨迹、拦截与延迟等手里有发货单的事件使用。
     */
    String bizCodeOfDelivery(DeliveryOrderRow d) {
        if (d == null) {
            return NO_BIZ_CODE;
        }
        return d.bizCode != null && !d.bizCode.isBlank() ? d.bizCode : bizCodeOf(d.orderNo);
    }

    /**
     * 包裹所属子单的业务身份（平台 SPI A9，变更 platform-spi #72）：取包裹上的 biz_code；A9 之前写入、回填不到的存量行为空时
     * 按 order_no 回查履约单（与 A8 相同）。买家自寄且没有预付面单的退货包裹 order_no 是售后单号，只能靠包裹上的值。
     */
    String bizCodeOfPackage(PackageRow p) {
        if (p == null) {
            return NO_BIZ_CODE;
        }
        return p.bizCode != null && !p.bizCode.isBlank() ? p.bizCode : bizCodeOf(p.orderNo);
    }

    List<DeliveryOrderRow> deliveriesOf(String orderNo) {
        return deliveries.selectList(
                new QueryWrapper<DeliveryOrderRow>().eq("order_no", orderNo).orderByAsc("id"));
    }

    List<DeliveryItemRow> items(String deliveryNo) {
        return deliveryItems.selectList(new QueryWrapper<DeliveryItemRow>()
                .eq("delivery_no", deliveryNo)
                .orderByAsc("item_id"));
    }

    List<PackageRow> packagesOf(String bizNo) {
        return packages.selectList(
                new QueryWrapper<PackageRow>().eq("biz_no", bizNo).orderByAsc("seq"));
    }

    PackageRow pkg(String packageNo) {
        PackageRow p = packages.selectOne(new QueryWrapper<PackageRow>().eq("package_no", packageNo));
        if (p == null) {
            throw new BizException(FulfillmentError.FUL_PACKAGE_NOT_FOUND);
        }
        return p;
    }

    PackageRow pkgForUpdate(String packageNo) {
        return packages.selectOne(
                new QueryWrapper<PackageRow>().eq("package_no", packageNo).last("FOR UPDATE"));
    }

    List<PackageItemRow> packageItems(String packageNo) {
        return packageItems.selectList(
                new QueryWrapper<PackageItemRow>().eq("package_no", packageNo).orderByAsc("item_id"));
    }

    Map<String, List<PackageItemRow>> packageItems(Collection<String> packageNos) {
        Map<String, List<PackageItemRow>> out = new LinkedHashMap<>();
        if (packageNos.isEmpty()) {
            return out;
        }
        for (PackageItemRow r : packageItems.selectList(
                new QueryWrapper<PackageItemRow>().in("package_no", packageNos).orderByAsc("item_id"))) {
            out.computeIfAbsent(r.packageNo, k -> new ArrayList<>()).add(r);
        }
        return out;
    }

    int nextPackageSeq(String bizNo) {
        return packagesOf(bizNo).stream().mapToInt(p -> p.seq).max().orElse(0) + 1;
    }

    FulfillmentSettingRow setting(long sellerId) {
        FulfillmentSettingRow s = settings.selectById(sellerId);
        if (s == null) {
            s = new FulfillmentSettingRow();
            s.sellerId = sellerId;
            s.autoLabelEnabled = true;
            s.coolingMinutes = 30;
            s.labelMode = "PER_ORDER";
            s.shipTrigger = "SCAN";
            s.showTrackingBeforePickup = true;
            s.courierPickupEnabled = false;
            s.ruleVersion = 0;
            s.version = 0;
        }
        return s;
    }

    List<ShipRules.Rule> rules(long sellerId) {
        List<ShipRules.Rule> out = new ArrayList<>();
        for (ShippingRuleRow r : rules.selectList(new QueryWrapper<ShippingRuleRow>()
                .eq("seller_id", sellerId)
                .orderByAsc("priority")
                .orderByAsc("id"))) {
            out.add(new ShipRules.Rule(
                    r.priority,
                    r.direction,
                    r.weightMinOz,
                    r.weightMaxOz,
                    strings(r.addressTypes),
                    strings(r.hazmatClasses),
                    r.maxLengthIn,
                    r.maxGirthIn,
                    strings(r.candidateServices),
                    r.strategy,
                    r.maxTransitDays,
                    Boolean.TRUE.equals(r.enabled)));
        }
        return out;
    }

    List<ParcelEstimator.Preset> presets(long sellerId) {
        return presets.selectList(new QueryWrapper<PackagingPresetRow>().eq("seller_id", sellerId)).stream()
                .map(p -> new ParcelEstimator.Preset(
                        p.code,
                        p.lengthIn,
                        p.widthIn,
                        p.heightIn,
                        p.tareWeightOz,
                        p.maxWeightOz,
                        Boolean.TRUE.equals(p.enabled)))
                .toList();
    }

    CarrierRow carrier(String code) {
        return code == null ? null : carriers.selectById(code);
    }

    String trackingUrl(String carrierCode, String trackingNo, String explicitUrl) {
        if (explicitUrl != null && !explicitUrl.isBlank()) {
            return explicitUrl;
        }
        CarrierRow c = carrier(carrierCode);
        return c == null || c.trackingUrlTemplate == null || trackingNo == null
                ? null
                : c.trackingUrlTemplate.replace("{trackingNo}", trackingNo);
    }

    static List<String> strings(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        return JSON.readValue(json, new TypeReference<List<String>>() {});
    }

    static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    static String json(Object o) {
        return o == null ? null : JSON.writeValueAsString(o);
    }

    // ---------------- 地址 ----------------

    /** 收件人（含明文个人信息，只在内存中使用）。 */
    record Receiver(PostalAddressDto address, String email) {}

    /**
     * 发货单的收件明文列（筛选与列表展示）。中国地址（设计 §5.5，cn-#24）：receiver_state CHAR(2) 写空串，省级名称写 receiver_province，
     * 区县与区划代码各自一列；邮编可空（写空串）。美国地址与原来一样，新列为空。
     */
    record ReceiverColumns(String zip, String state, String city, String province, String district, String regionCode) {

        static ReceiverColumns of(PostalAddressDto a) {
            String city = a.city() == null ? "" : a.city();
            String zip = a.zip() == null ? "" : a.zip();
            if ("CN".equals(a.country())) {
                return new ReceiverColumns(
                        zip,
                        "",
                        city,
                        a.state() == null ? "" : a.state(),
                        a.district() == null ? "" : a.district(),
                        a.regionCode());
            }
            return new ReceiverColumns(
                    zip, a.state() == null ? "" : a.state().toUpperCase(Locale.ROOT), city, "", "", null);
        }

        void applyTo(DeliveryOrderRow d) {
            d.receiverZip = zip;
            d.receiverState = state;
            d.receiverCity = city;
            d.receiverProvince = province;
            d.receiverDistrict = district;
            d.receiverRegionCode = regionCode;
        }

        void applyTo(UpdateWrapper<DeliveryOrderRow> u) {
            u.set("receiver_zip", zip)
                    .set("receiver_state", state)
                    .set("receiver_city", city)
                    .set("receiver_province", province)
                    .set("receiver_district", district)
                    .set("receiver_region_code", regionCode);
        }
    }

    byte[] encrypt(PostalAddressDto a, String email) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", a.name());
        m.put("company", a.company());
        m.put("street1", a.street1());
        m.put("street2", a.street2());
        m.put("city", a.city());
        m.put("state", a.state());
        m.put("zip", a.zip());
        m.put("country", a.country());
        m.put("phone", a.phone());
        m.put("email", email);
        // 中国地址才有（设计 §5.5，cn-#24）；美国地址不写这两个键，密文里的 JSON 形状不变
        if (a.district() != null) {
            m.put("district", a.district());
        }
        if (a.regionCode() != null) {
            m.put("regionCode", a.regionCode());
        }
        if (a.longitude() != null && a.latitude() != null) {
            m.put("longitude", a.longitude().toPlainString());
            m.put("latitude", a.latitude().toPlainString());
        }
        return cipher.encrypt(JSON.writeValueAsString(m).getBytes(StandardCharsets.UTF_8));
    }

    Receiver decrypt(byte[] snapshot) {
        Map<String, String> m = JSON.readValue(
                new String(cipher.decrypt(snapshot), StandardCharsets.UTF_8),
                new TypeReference<Map<String, String>>() {});
        return new Receiver(
                new PostalAddressDto(
                        m.get("name"),
                        m.get("company"),
                        m.get("street1"),
                        m.get("street2"),
                        m.get("city"),
                        m.get("state"),
                        m.get("zip"),
                        m.get("country"),
                        m.get("phone"),
                        m.get("district"),
                        m.get("regionCode"),
                        decimal(m.get("longitude")),
                        decimal(m.get("latitude"))),
                m.get("email"));
    }

    private static BigDecimal decimal(String v) {
        return v == null ? null : new BigDecimal(v);
    }

    static ChannelLogisticsApi.PostalAddress channelAddress(PostalAddressDto a, String email, Boolean residential) {
        return new ChannelLogisticsApi.PostalAddress(
                a.name(),
                a.company(),
                a.street1(),
                a.street2(),
                a.city(),
                a.state(),
                a.zip(),
                a.country() == null ? "US" : a.country(),
                a.phone(),
                email,
                residential,
                a.district(),
                a.regionCode());
    }

    /**
     * 轨迹订阅与查询带的手机号后四位（物流契约 1.2，中国站 C3-3e，cn-#49：顺丰按寄件人或收件人手机号后四位校验）。只在中国站给；
     * 取订单发货单的收货人手机号（退货件的寄件人即买家），没有时用仓库发货地址的手机号；取不到为空（轨迹由推送与轮询兜底）。不记日志。
     */
    String trackingPhoneLast4(String orderNo, Long warehouseId) {
        if (!SiteContext.chinaSite()) {
            return null;
        }
        try {
            if (orderNo != null) {
                DeliveryOrderRow d = deliveries.selectOne(new QueryWrapper<DeliveryOrderRow>()
                        .eq("order_no", orderNo)
                        .isNotNull("receiver_snapshot")
                        .last("LIMIT 1"));
                if (d != null) {
                    String tail =
                            phoneLast4(decrypt(d.receiverSnapshot).address().phone());
                    if (tail != null) {
                        return tail;
                    }
                }
            }
            if (warehouseId != null && warehouseId > 0) {
                ShipFromAddressRow s =
                        shipFrom.selectOne(new QueryWrapper<ShipFromAddressRow>().eq("warehouse_id", warehouseId));
                if (s != null) {
                    return phoneLast4(s.phone);
                }
            }
        } catch (RuntimeException e) {
            log.warn("tracking phone hint unavailable: error={}", e.getClass().getSimpleName());
        }
        return null;
    }

    /** 应用层加密（面单文件含收件地址）。 */
    byte[] seal(byte[] plain) {
        return cipher.encrypt(plain);
    }

    byte[] open(byte[] sealed) {
        return cipher.decrypt(sealed);
    }

    /** 电话号码的后四位数字；不足 4 位为空。 */
    static String phoneLast4(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        return digits.length() < 4 ? null : digits.substring(digits.length() - 4);
    }

    /** 发货（或退货收件）地址：ship_from_address 优先，未登记时用库存仓库地址。 */
    ChannelLogisticsApi.PostalAddress warehouseAddress(long sellerId, long warehouseId) {
        ShipFromAddressRow s =
                shipFrom.selectOne(new QueryWrapper<ShipFromAddressRow>().eq("warehouse_id", warehouseId));
        if (s != null) {
            return new ChannelLogisticsApi.PostalAddress(
                    s.name,
                    s.company,
                    s.street1,
                    s.street2,
                    s.city,
                    s.state,
                    s.zip,
                    s.country == null ? SiteContext.country() : s.country,
                    s.phone,
                    null,
                    false,
                    s.district,
                    s.regionCode);
        }
        for (WarehouseAdminApi.WarehouseView w : warehouses.listWarehouses(sellerId)) {
            if (w.id() == warehouseId && w.address() != null) {
                WarehouseAdminApi.AddressDto a = w.address();
                return new ChannelLogisticsApi.PostalAddress(
                        "Shipping Dept",
                        w.name(),
                        a.line1(),
                        a.line2(),
                        a.city(),
                        a.state(),
                        a.postalCode(),
                        a.country() == null ? SiteContext.country() : a.country(),
                        null,
                        null,
                        false,
                        a.district(),
                        a.regionCode());
            }
        }
        throw new BizException(
                FulfillmentError.FUL_STATE_INVALID,
                MessageText.variant(FulfillmentError.FUL_STATE_INVALID, "noShipFrom", warehouseId));
    }

    long shipFromId(long warehouseId) {
        ShipFromAddressRow s =
                shipFrom.selectOne(new QueryWrapper<ShipFromAddressRow>().eq("warehouse_id", warehouseId));
        return s == null ? 0L : s.id;
    }

    static BigDecimal remaining(DeliveryItemRow i) {
        return i.quantity.subtract(i.shippedQuantity).subtract(i.interceptedQuantity);
    }
}
