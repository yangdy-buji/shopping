package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.InstantSettings;
import com.yuanyuan.merchant.api.MerchantApi.InstantTier;
import com.yuanyuan.merchant.api.MerchantApi.PickupSettings;
import com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand;
import com.yuanyuan.merchant.api.MerchantApi.StorePlace;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import com.yuanyuan.merchant.api.OpeningHours;
import com.yuanyuan.product.api.ProductMediaApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.GeoRegionApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.inventory.ChinaRegions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“门店管理”（服务券适用门店；迭代 5 切片 5A，变更 iteration-5 #9）：列表、新建、修改（version）、启用 / 停用（status）。
 * 权限 merchant:store；门店列表的读接口也对核销员（fulfillment:voucher:redeem）与商品编辑（product:offer，选择适用门店）开放。写操作与审计同一事务。
 */
@Tag(name = "admin-store")
@RestController
@RequestMapping("/api/admin/v1/merchant/stores")
class StoreAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final MerchantApi merchants;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final GeoRegionApi geo;
    private final WarehouseAdminApi warehouses;
    private final ProductMediaApi media;
    private final ObjectStorage storage;

    StoreAdminController(
            MerchantApi merchants,
            AuditApi audit,
            TransactionTemplate tx,
            GeoRegionApi geo,
            WarehouseAdminApi warehouses,
            ProductMediaApi media,
            ObjectStorage storage) {
        this.merchants = merchants;
        this.audit = audit;
        this.tx = tx;
        this.geo = geo;
        this.warehouses = warehouses;
        this.media = media;
        this.storage = storage;
    }

    record StoreItem(
            String id,
            String name,
            String address,
            String city,
            String state,
            String zip,
            String timezone,
            String status,
            int version,
            String district,
            String regionCode,
            String phone,
            StorePickup pickup,
            StoreInstant instant) {
        static StoreItem of(StoreView s, ObjectStorage storage) {
            return new StoreItem(
                    String.valueOf(s.id()),
                    s.name(),
                    s.address(),
                    s.city(),
                    s.state(),
                    s.zip(),
                    s.timezone(),
                    s.status(),
                    s.version(),
                    s.district(),
                    s.regionCode(),
                    s.phone(),
                    StorePickup.of(s.pickup(), storage),
                    StoreInstant.of(s.instant()));
        }
    }

    record StoreSaveRequest(
            String name,
            String address,
            String city,
            String state,
            String zip,
            String timezone,
            String status,
            Integer version,
            String regionCode,
            String phone,
            StorePickup pickup,
            StoreInstant instant) {}

    /** 一档配送费：不超过 maxMeters 米收 fee（元，两位小数）。 */
    record StoreInstantTier(int maxMeters, String fee) {}

    /** 同城即时配送设置（cn-#170）：发货点、营业时间、电话与坐标用自提设置里的同一份；minAmount 起送价（元），prepMinutes 付款后多久能交给骑手，都可空。 */
    record StoreInstant(boolean enabled, List<StoreInstantTier> tiers, String minAmount, Integer prepMinutes) {
        static StoreInstant of(InstantSettings i) {
            return new StoreInstant(
                    i.enabled(),
                    i.tiers().stream()
                            .map(t -> new StoreInstantTier(
                                    t.maxMeters(), t.fee().amount().toPlainString()))
                            .toList(),
                    i.minAmount() == null ? null : i.minAmount().amount().toPlainString(),
                    i.prepMinutes());
        }

        static InstantSettings parse(StoreInstant i) {
            if (i == null) {
                return null;
            }
            return new InstantSettings(
                    i.enabled(),
                    i.tiers() == null
                            ? List.of()
                            : i.tiers().stream()
                                    .map(t -> new InstantTier(
                                            t.maxMeters(), money(t.fee(), "merchant.storeInstantTiers")))
                                    .toList(),
                    i.minAmount() == null || i.minAmount().isBlank()
                            ? null
                            : money(i.minAmount(), "merchant.storeInstantMinAmount"),
                    i.prepMinutes());
        }

        private static Money money(String v, String variant) {
            if (v == null || !v.strip().matches("\\d{1,6}(\\.\\d{1,2})?")) {
                throw invalid(variant);
            }
            return Money.of(new BigDecimal(v.strip()), SiteContext.currency());
        }
    }

    /** 一段营业时间，HH:mm。 */
    record StoreHourRange(String open, String close) {}

    /**
     * @param weekly 键为 MONDAY … SUNDAY；没有的为休息
     * @param closedDates 临时停业日期 yyyy-MM-dd
     */
    record StoreHours(Map<String, List<StoreHourRange>> weekly, List<String> closedDates) {
        static StoreHours of(OpeningHours h) {
            Map<String, List<StoreHourRange>> weekly = new LinkedHashMap<>();
            h.weekly()
                    .forEach((d, ranges) -> weekly.put(
                            d.name(),
                            ranges.stream()
                                    .map(r -> new StoreHourRange(
                                            r.open().toString(), r.close().toString()))
                                    .toList()));
            return new StoreHours(
                    weekly,
                    h.closedDates().stream().sorted().map(LocalDate::toString).toList());
        }

        static OpeningHours parse(StoreHours h) {
            if (h == null) {
                return OpeningHours.none();
            }
            try {
                Map<DayOfWeek, List<OpeningHours.Range>> weekly = new EnumMap<>(DayOfWeek.class);
                if (h.weekly() != null) {
                    h.weekly()
                            .forEach((d, ranges) -> weekly.put(
                                    DayOfWeek.valueOf(d),
                                    ranges == null
                                            ? List.of()
                                            : ranges.stream()
                                                    .map(r -> new OpeningHours.Range(
                                                            LocalTime.parse(r.open()), LocalTime.parse(r.close())))
                                                    .toList()));
                }
                HashSet<LocalDate> closed = new HashSet<>();
                if (h.closedDates() != null) {
                    h.closedDates().forEach(d -> closed.add(LocalDate.parse(d)));
                }
                return new OpeningHours(weekly, closed);
            } catch (IllegalArgumentException | DateTimeException | NullPointerException e) {
                throw invalid("merchant.storeHours");
            }
        }
    }

    /** 门店自提设置（cn-#144）；warehouseId 为关联的发货点，prepMinutes 为空取站点缺省；cutoffTime、readyTime（HH:mm）一起填表示当天截单、次日几点后可取；longitude、latitude 为 gcj02 坐标，photos 第一张是门头照（cn-#151）。 */
    record StorePickup(
            boolean enabled,
            boolean selfServiceEnabled,
            String warehouseId,
            StoreHours businessHours,
            StoreHours staffedHours,
            Integer prepMinutes,
            String note,

            @jakarta.validation.constraints.Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d")
            String cutoffTime,

            @jakarta.validation.constraints.Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d")
            String readyTime,

            String longitude,
            String latitude,
            List<StorePhoto> photos) {
        static StorePickup of(PickupSettings p, ObjectStorage storage) {
            return new StorePickup(
                    p.enabled(),
                    p.selfServiceEnabled(),
                    p.warehouseId() == null ? null : String.valueOf(p.warehouseId()),
                    StoreHours.of(p.businessHours()),
                    StoreHours.of(p.staffedHours()),
                    p.prepMinutes(),
                    p.note(),
                    p.cutoffTime() == null ? null : p.cutoffTime().toString(),
                    p.readyTime() == null ? null : p.readyTime().toString(),
                    p.place().longitude() == null ? null : p.place().longitude().toPlainString(),
                    p.place().latitude() == null ? null : p.place().latitude().toPlainString(),
                    p.place().photoKeys().stream()
                            .map(k -> new StorePhoto(k, storage.publicUrl(k)))
                            .toList());
        }
    }

    /** 门店照片；保存时只看 key，url 是读侧的展示地址。 */
    record StorePhoto(String key, String url) {}

    record StoreUploadRequest(String fileName, String contentType, long sizeBytes) {}

    record StoreWarehouseOption(String warehouseId, String code, String name, String address) {}

    @Operation(summary = "可关联到门店的发货点（启用的仓库）")
    @RequirePermission(Permissions.MERCHANT_STORE)
    @GetMapping("/pickup-warehouses")
    List<StoreWarehouseOption> pickupWarehouses() {
        return warehouses.listWarehouses(SELLER).stream()
                .filter(w -> "ACTIVE".equals(w.status()))
                .map(w -> new StoreWarehouseOption(
                        String.valueOf(w.id()),
                        w.code(),
                        w.name(),
                        w.address() == null
                                ? null
                                : w.address().city() + " " + w.address().line1()))
                .toList();
    }

    @Operation(operationId = "storeCreatePhotoUpload", summary = "签发门店照片预签名上传地址（浏览器直传，PUT 时带相同 Content-Type）")
    @RequirePermission(Permissions.MERCHANT_STORE)
    @PostMapping("/photos/uploads")
    ProductMediaApi.UploadTicket photoUpload(@RequestBody StoreUploadRequest req) {
        return media.createImageUpload(req.fileName(), req.contentType(), req.sizeBytes());
    }

    @Operation(summary = "门店列表（含停用）")
    @RequirePermission({Permissions.MERCHANT_STORE, Permissions.FULFILLMENT_VOUCHER_REDEEM, Permissions.PRODUCT_OFFER})
    @GetMapping
    List<StoreItem> list() {
        return merchants.listStores(SELLER, false).stream()
                .map(s -> StoreItem.of(s, storage))
                .toList();
    }

    @Operation(summary = "新建门店")
    @RequirePermission(Permissions.MERCHANT_STORE)
    @PostMapping
    StoreItem create(@RequestBody StoreSaveRequest req, HttpServletRequest http) {
        return save(null, req, http);
    }

    @Operation(summary = "修改门店（version 乐观锁；status ACTIVE / DISABLED）")
    @RequirePermission(Permissions.MERCHANT_STORE)
    @PutMapping("/{id}")
    StoreItem update(@PathVariable String id, @RequestBody StoreSaveRequest req, HttpServletRequest http) {
        return save(VoucherDeskAdminController.id(id, "id"), req, http);
    }

    private StoreItem save(Long id, StoreSaveRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        boolean china = SiteContext.chinaSite();
        // 中国站省市区名称以区划表为准，不信任前端传的名称；区划无效时 regionCode 传空，由商家模块报“请选择省市区”
        ChinaRegions.Names names = china ? ChinaRegions.resolve(geo, req.regionCode()) : null;
        PickupSettings pickup =
                pickup(req.pickup(), req.instant() != null && req.instant().enabled());
        InstantSettings instant = StoreInstant.parse(req.instant());
        return tx.execute(s -> {
            StoreView v = merchants.saveStore(new SaveStoreCommand(
                    id,
                    SELLER,
                    req.name(),
                    req.address(),
                    names == null ? req.city() : names.city(),
                    names == null ? req.state() : names.province(),
                    req.zip(),
                    req.timezone(),
                    req.status(),
                    req.version(),
                    names == null ? null : names.district(),
                    names == null ? null : req.regionCode().strip(),
                    req.phone(),
                    pickup,
                    instant));
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    SELLER,
                    "merchant:store:save",
                    "STORE",
                    String.valueOf(v.id()),
                    Map.of(
                            "name",
                            v.name(),
                            "status",
                            v.status(),
                            "pickup",
                            v.pickup().enabled(),
                            "selfPickup",
                            v.pickup().selfServiceEnabled(),
                            "instant",
                            v.instant().enabled()),
                    null,
                    http.getRemoteAddr()));
            return StoreItem.of(v, storage);
        });
    }

    /** 自提设置：发货点须是本卖家启用的仓库（商家模块不依赖库存，在这里校验）；没传时不改已有设置。 */
    private PickupSettings pickup(StorePickup p, boolean instant) {
        if (p == null) {
            return null;
        }
        Long warehouseId = null;
        if (p.warehouseId() != null && !p.warehouseId().isBlank()) {
            warehouseId = VoucherDeskAdminController.id(p.warehouseId(), "warehouseId");
            WarehouseView w = null;
            for (WarehouseView x : warehouses.listWarehouses(SELLER)) {
                if (x.id() == warehouseId) {
                    w = x;
                }
            }
            if (w == null || ((p.enabled() || instant) && !"ACTIVE".equals(w.status()))) {
                throw invalid("merchant.storeWarehouse");
            }
        }
        return new PickupSettings(
                StoreHours.parse(p.businessHours()),
                StoreHours.parse(p.staffedHours()),
                warehouseId,
                p.enabled(),
                p.selfServiceEnabled(),
                p.prepMinutes(),
                p.note(),
                time(p.cutoffTime()),
                time(p.readyTime()),
                new StorePlace(
                        degrees(p.longitude()),
                        degrees(p.latitude()),
                        p.photos() == null
                                ? List.of()
                                : p.photos().stream()
                                        .map(x -> x == null || x.key() == null ? "" : x.key())
                                        .toList()));
    }

    private static BigDecimal degrees(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(v.strip());
        } catch (NumberFormatException e) {
            throw invalid("merchant.storeLocation");
        }
    }

    private static java.time.LocalTime time(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalTime.parse(v);
        } catch (DateTimeException e) {
            throw invalid("merchant.storeCutoff");
        }
    }

    private static BizException invalid(String variant) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, variant));
    }
}
