package com.yuanyuan.merchant.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteBrand;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.infrastructure.InstantSettingsJson;
import com.yuanyuan.merchant.infrastructure.OpeningHoursJson;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.SellerRow;
import com.yuanyuan.merchant.infrastructure.ShopMapper;
import com.yuanyuan.merchant.infrastructure.ShopRow;
import com.yuanyuan.merchant.infrastructure.StoreMapper;
import com.yuanyuan.merchant.infrastructure.StorePhotosJson;
import com.yuanyuan.merchant.infrastructure.StoreRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MerchantService implements MerchantApi {

    /** 备货时长上限：按营业时间累计 10 天。 */
    static final int MAX_PREP_MINUTES = 10 * 24 * 60;

    static final int MAX_PHOTOS = 3;

    /** 即时配送的最远距离与档数上限；平台另有更紧的运行参数，在结算时生效。 */
    static final int MAX_INSTANT_METERS = 30_000;

    static final int MAX_INSTANT_TIERS = 10;

    /** 商品图片上传接口签发的 key（公开读）。 */
    static final Pattern PHOTO_KEY = Pattern.compile("product/\\d{4}/\\d{2}/\\d+\\.(jpg|png|webp)");

    static final Set<String> STORE_STATUS = Set.of("ACTIVE", "DISABLED");

    /** 自营卖家类型（seller.type，一期平台是唯一卖家）。 */
    static final String SELF_OPERATED = "SELF_OPERATED";

    private final SellerMapper sellers;
    private final ShopMapper shops;
    private final StoreMapper stores;
    private final IdGenerator ids;
    private final Clock clock;

    MerchantService(SellerMapper sellers, ShopMapper shops, StoreMapper stores, IdGenerator ids, Clock clock) {
        this.sellers = sellers;
        this.shops = shops;
        this.stores = stores;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public SellerView getSeller(long sellerId) {
        SellerRow r = sellers.selectById(sellerId);
        if (r == null) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.seller"));
        }
        return new SellerView(
                r.id, displayName(r.type, r.name), r.type, r.status, CooperationMode.orSelf(r.cooperationMode));
    }

    @Override
    public ShopView getShop(long shopId) {
        ShopRow r = shops.selectById(shopId);
        if (r == null) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.shop"));
        }
        SellerRow seller = sellers.selectById(r.sellerId);
        return new ShopView(
                r.id, r.sellerId, displayName(seller == null ? null : seller.type, r.name), r.logoUrl, r.status);
    }

    /**
     * 自营卖家与它的店铺对买家展示站点品牌名（用户 2026-12-17：品牌按业务身份配置，站点身份的 settings.brand.name）；
     * 二期入驻商家用自己库里的名称。
     */
    static String displayName(String sellerType, String stored) {
        return SELF_OPERATED.equals(sellerType) ? SiteBrand.name() : stored;
    }

    // ---------------- 门店（迭代 5 切片 5A） ----------------

    @Override
    public List<StoreView> listStores(long sellerId, boolean activeOnly) {
        QueryWrapper<StoreRow> q = new QueryWrapper<StoreRow>().eq("seller_id", sellerId);
        if (activeOnly) {
            q.eq("status", "ACTIVE");
        }
        return stores.selectList(q.orderByAsc("id")).stream()
                .map(MerchantService::view)
                .toList();
    }

    @Override
    public List<StoreView> getStores(List<Long> storeIds) {
        if (storeIds == null || storeIds.isEmpty()) {
            return List.of();
        }
        return stores.selectBatchIds(storeIds).stream()
                .map(MerchantService::view)
                .toList();
    }

    @Override
    public boolean canRedeemAt(long sellerId, long storeId) {
        StoreRow r = stores.selectById(storeId);
        return r != null && r.sellerId == sellerId && "ACTIVE".equals(r.status);
    }

    @Override
    @Transactional
    public StoreView saveStore(SaveStoreCommand cmd) {
        return saveStore(cmd, SiteContext.chinaSite());
    }

    StoreView saveStore(SaveStoreCommand cmd, boolean chinaSite) {
        validate(cmd, chinaSite);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (cmd.id() == null) {
            StoreRow r = new StoreRow();
            r.id = ids.nextId();
            r.sellerId = cmd.sellerId();
            fill(r, cmd);
            r.version = 0;
            r.createdAt = now;
            r.updatedAt = now;
            fillPickup(r, cmd.pickup() == null ? PickupSettings.off() : cmd.pickup());
            fillInstant(r, cmd.instant() == null ? InstantSettings.OFF : cmd.instant());
            try {
                stores.insert(r);
            } catch (DuplicateKeyException e) {
                throw invalid("merchant.storeWarehouseTaken");
            }
            return view(r);
        }
        StoreRow cur = stores.selectById(cmd.id());
        if (cur == null || cur.sellerId != cmd.sellerId()) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND, MessageText.variant(CommonError.COMMON_NOT_FOUND, "merchant.store"));
        }
        int expected = cmd.expectedVersion() == null ? cur.version : cmd.expectedVersion();
        StoreRow r = new StoreRow();
        fill(r, cmd);
        r.updatedAt = now;
        r.version = expected + 1;
        // 更新默认跳过 null 列：可清空的列显式写
        UpdateWrapper<StoreRow> where = new UpdateWrapper<StoreRow>()
                .eq("id", cmd.id())
                .eq("version", expected)
                .set("district", r.district)
                .set("region_code", r.regionCode)
                .set("phone", r.phone);
        if (cmd.pickup() != null) {
            fillPickup(r, cmd.pickup());
            where.set("warehouse_id", r.warehouseId)
                    .set("pickup_prep_minutes", r.pickupPrepMinutes)
                    .set("pickup_note", r.pickupNote)
                    .set("pickup_cutoff_time", r.pickupCutoffTime)
                    .set("pickup_ready_time", r.pickupReadyTime)
                    .set("longitude", r.longitude)
                    .set("latitude", r.latitude);
        }
        if (cmd.instant() != null) {
            fillInstant(r, cmd.instant());
        }
        int n;
        try {
            n = stores.update(r, where);
        } catch (DuplicateKeyException e) {
            throw invalid("merchant.storeWarehouseTaken");
        }
        if (n == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        return view(stores.selectById(cmd.id()));
    }

    private static void fill(StoreRow r, SaveStoreCommand cmd) {
        r.name = cmd.name().trim();
        r.address = cmd.address().trim();
        r.city = cmd.city().trim();
        r.regionCode = trimToNull(cmd.regionCode());
        r.district = trimToNull(cmd.district());
        r.phone = trimToNull(cmd.phone());
        r.state = r.regionCode == null
                ? cmd.state().trim().toUpperCase(Locale.ROOT)
                : cmd.state().trim();
        r.zip = cmd.zip() == null ? "" : cmd.zip().trim();
        r.timezone = cmd.timezone() == null || cmd.timezone().isBlank()
                ? SiteContext.businessZone().getId()
                : cmd.timezone();
        r.status = cmd.status() == null ? "ACTIVE" : cmd.status().toUpperCase(Locale.ROOT);
    }

    private static void fillPickup(StoreRow r, PickupSettings p) {
        r.businessHours = OpeningHoursJson.write(p.businessHours());
        r.staffedHours = OpeningHoursJson.write(p.staffedHours());
        r.warehouseId = p.warehouseId();
        r.pickupEnabled = p.enabled();
        r.selfPickupEnabled = p.selfServiceEnabled();
        r.pickupPrepMinutes = p.prepMinutes();
        r.pickupNote = trimToNull(p.note());
        r.pickupCutoffTime = p.cutoffTime();
        r.pickupReadyTime = p.readyTime();
        r.longitude = p.place().longitude();
        r.latitude = p.place().latitude();
        r.photos = StorePhotosJson.write(p.place().photoKeys());
    }

    private static void fillInstant(StoreRow r, InstantSettings i) {
        r.instantEnabled = i.enabled();
        r.instantSettings = InstantSettingsJson.write(i);
    }

    /**
     * @param chinaSite 中国站：省市区与 6 位区划代码必填、邮编选填；其他站点：两位州代码与邮编必填
     */
    static void validate(SaveStoreCommand cmd, boolean chinaSite) {
        if (chinaSite) {
            if (blank(cmd.name())
                    || blank(cmd.address())
                    || blank(cmd.city())
                    || blank(cmd.state())
                    || cmd.regionCode() == null
                    || !cmd.regionCode().trim().matches("\\d{6}")) {
                throw invalid("merchant.storeFieldsCn");
            }
        } else if (blank(cmd.name())
                || blank(cmd.address())
                || blank(cmd.city())
                || blank(cmd.zip())
                || cmd.state() == null
                || !cmd.state().trim().matches("[A-Za-z]{2}")) {
            throw invalid("merchant.storeFields");
        }
        if (cmd.name().trim().length() > 128 || cmd.address().trim().length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "merchant.storeFields"));
        }
        if (cmd.status() != null && !STORE_STATUS.contains(cmd.status().toUpperCase(Locale.ROOT))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "merchant.storeStatus"));
        }
        if (cmd.timezone() != null && !cmd.timezone().isBlank()) {
            try {
                ZoneId.of(cmd.timezone());
            } catch (DateTimeException e) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "merchant.storeTimezone"));
            }
        }
        if (cmd.phone() != null && cmd.phone().trim().length() > 32) {
            throw invalid("merchant.storePhone");
        }
        validatePickup(cmd);
        validateInstant(cmd);
    }

    /** 开通即时配送须有电话、营业时间、发货点与坐标（算距离、给骑手导航）；距离从近到远、配送费不随距离变少。 */
    private static void validateInstant(SaveStoreCommand cmd) {
        InstantSettings i = cmd.instant();
        if (i == null) {
            return;
        }
        PickupSettings p = cmd.pickup();
        if (i.enabled()
                && (p == null
                        || blank(cmd.phone())
                        || p.businessHours().isEmpty()
                        || p.warehouseId() == null
                        || p.place().longitude() == null
                        || i.tiers().isEmpty())) {
            throw invalid("merchant.storeInstantIncomplete");
        }
        InstantTier last = null;
        for (InstantTier t : i.tiers()) {
            if (t.maxMeters() < 100
                    || t.maxMeters() > MAX_INSTANT_METERS
                    || t.fee().amount().signum() < 0
                    || (last != null
                            && (t.maxMeters() <= last.maxMeters() || t.fee().compareTo(last.fee()) < 0))) {
                throw invalid("merchant.storeInstantTiers");
            }
            last = t;
        }
        if (i.tiers().size() > MAX_INSTANT_TIERS) {
            throw invalid("merchant.storeInstantTiers");
        }
        if (i.minAmount() != null && i.minAmount().amount().signum() < 0) {
            throw invalid("merchant.storeInstantMinAmount");
        }
        if (i.prepMinutes() != null && (i.prepMinutes() < 1 || i.prepMinutes() > MAX_PREP_MINUTES)) {
            throw invalid("merchant.storePrepMinutes");
        }
    }

    /** 开通自提须有电话、营业时间与发货点；自助取件须先开通自提；店员在店时间须在营业时间内。 */
    private static void validatePickup(SaveStoreCommand cmd) {
        PickupSettings p = cmd.pickup();
        if (p == null) {
            return;
        }
        if (p.enabled() && (blank(cmd.phone()) || p.businessHours().isEmpty() || p.warehouseId() == null)) {
            throw invalid("merchant.storePickupIncomplete");
        }
        if (p.selfServiceEnabled() && !p.enabled()) {
            throw invalid("merchant.storeSelfPickup");
        }
        if (!p.businessHours().contains(p.staffedHours())) {
            throw invalid("merchant.storeStaffedHours");
        }
        if (p.prepMinutes() != null && (p.prepMinutes() < 1 || p.prepMinutes() > MAX_PREP_MINUTES)) {
            throw invalid("merchant.storePrepMinutes");
        }
        if ((p.cutoffTime() == null) != (p.readyTime() == null)) {
            throw invalid("merchant.storeCutoff");
        }
        if (p.note() != null && p.note().trim().length() > 255) {
            throw invalid("merchant.storePickupNote");
        }
        validatePlace(p.place());
    }

    /** 坐标须成对且落在中国范围内（经纬度填反也会被拦下）；照片最多 3 张，只收图片上传接口签发的 key。 */
    private static void validatePlace(StorePlace place) {
        if ((place.longitude() == null) != (place.latitude() == null)
                || (place.longitude() != null
                        && (!between(place.longitude(), 73, 136) || !between(place.latitude(), 3, 54)))) {
            throw invalid("merchant.storeLocation");
        }
        if (place.photoKeys().size() > MAX_PHOTOS
                || place.photoKeys().stream()
                        .anyMatch(k -> !PHOTO_KEY.matcher(k).matches())) {
            throw invalid("merchant.storePhotos");
        }
    }

    private static boolean between(BigDecimal v, int min, int max) {
        return v.compareTo(BigDecimal.valueOf(min)) >= 0 && v.compareTo(BigDecimal.valueOf(max)) <= 0;
    }

    private static BizException invalid(String variant) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, variant));
    }

    private static String trimToNull(String s) {
        return blank(s) ? null : s.trim();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static StoreView view(StoreRow r) {
        return new StoreView(
                r.id,
                r.sellerId,
                r.name,
                r.address,
                r.city,
                r.state,
                r.zip,
                r.timezone,
                r.status,
                r.version,
                r.district,
                r.regionCode,
                r.phone,
                new PickupSettings(
                        OpeningHoursJson.read(r.businessHours),
                        OpeningHoursJson.read(r.staffedHours),
                        r.warehouseId,
                        Boolean.TRUE.equals(r.pickupEnabled),
                        Boolean.TRUE.equals(r.selfPickupEnabled),
                        r.pickupPrepMinutes,
                        r.pickupNote,
                        r.pickupCutoffTime,
                        r.pickupReadyTime,
                        new StorePlace(r.longitude, r.latitude, StorePhotosJson.read(r.photos))),
                InstantSettingsJson.read(Boolean.TRUE.equals(r.instantEnabled), r.instantSettings));
    }
}
