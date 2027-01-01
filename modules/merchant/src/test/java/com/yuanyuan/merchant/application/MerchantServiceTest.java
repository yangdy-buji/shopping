package com.yuanyuan.merchant.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.merchant.api.MerchantApi.InstantSettings;
import com.yuanyuan.merchant.api.MerchantApi.InstantTier;
import com.yuanyuan.merchant.api.MerchantApi.PickupSettings;
import com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import com.yuanyuan.merchant.api.OpeningHours;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.SellerRow;
import com.yuanyuan.merchant.infrastructure.ShopMapper;
import com.yuanyuan.merchant.infrastructure.ShopRow;
import com.yuanyuan.merchant.infrastructure.StoreMapper;
import com.yuanyuan.merchant.infrastructure.StoreRow;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/** 卖家 / 店铺不存在：错误码、资源 key 与英文文案（提示文案 I18N 第二阶段 · X 组，变更 iteration-4 #260–#264）；门店（迭代 5 切片 5A）。 */
class MerchantServiceTest {

    private final StoreMapper stores = mock(StoreMapper.class);
    private final MerchantService service = new MerchantService(
            mock(SellerMapper.class), mock(ShopMapper.class), stores, mock(IdGenerator.class), Clock.systemUTC());

    @Test
    void notFound() {
        assertThatThrownBy(() -> service.getSeller(404L))
                .isInstanceOf(BizException.class)
                .hasMessage("Seller not found.")
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_NOT_FOUND.merchant.seller");
        assertThatThrownBy(() -> service.getShop(404L))
                .isInstanceOf(BizException.class)
                .hasMessage("Shop not found.")
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_NOT_FOUND.merchant.shop");
    }

    @Test
    void selfOperatedSellerAndItsShopShowTheSiteBrand() {
        SellerMapper sellers = mock(SellerMapper.class);
        ShopMapper shops = mock(ShopMapper.class);
        SellerRow self = new SellerRow();
        self.id = 1L;
        self.name = "VS Mall";
        self.type = "SELF_OPERATED";
        self.status = "ACTIVE";
        SellerRow other = new SellerRow();
        other.id = 2L;
        other.name = "Acme Outfitters";
        other.type = "MERCHANT";
        other.status = "ACTIVE";
        when(sellers.selectById(1L)).thenReturn(self);
        when(sellers.selectById(2L)).thenReturn(other);
        ShopRow selfShop = new ShopRow();
        selfShop.id = 1L;
        selfShop.sellerId = 1L;
        selfShop.name = "VS Mall";
        ShopRow otherShop = new ShopRow();
        otherShop.id = 2L;
        otherShop.sellerId = 2L;
        otherShop.name = "Acme Outfitters";
        when(shops.selectById(1L)).thenReturn(selfShop);
        when(shops.selectById(2L)).thenReturn(otherShop);
        MerchantService s = new MerchantService(sellers, shops, stores, mock(IdGenerator.class), Clock.systemUTC());

        // 未初始化 SiteBrand（不经 Spring）取美国站品牌
        assertThat(s.getSeller(1L).name()).isEqualTo("VS Goods");
        assertThat(s.getShop(1L).name()).isEqualTo("VS Goods");
        assertThat(s.getSeller(2L).name()).isEqualTo("Acme Outfitters");
        assertThat(s.getShop(2L).name()).isEqualTo("Acme Outfitters");
    }

    @Test
    void storeFieldsAreValidated() {
        assertThatThrownBy(() -> MerchantService.validate(
                        new SaveStoreCommand(
                                null, 1, "A", "1 Main", "Oakland", "California", "94607", null, null, null),
                        false))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeFields");
        assertThatThrownBy(() -> MerchantService.validate(
                        new SaveStoreCommand(null, 1, "A", "1 Main", "Oakland", "CA", "94607", "Mars/Base", null, null),
                        false))
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeTimezone");
        assertThatThrownBy(() -> MerchantService.validate(
                        new SaveStoreCommand(null, 1, "A", "1 Main", "Oakland", "CA", "94607", null, "OPEN", null),
                        false))
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeStatus");
    }

    @Test
    void redemptionNeedsAnActiveStoreOfTheSeller() {
        StoreRow r = new StoreRow();
        r.id = 7L;
        r.sellerId = 1L;
        r.status = "ACTIVE";
        when(stores.selectById(7L)).thenReturn(r);
        assertThat(service.canRedeemAt(1, 7)).isTrue();
        assertThat(service.canRedeemAt(2, 7)).isFalse();
        r.status = "DISABLED";
        assertThat(service.canRedeemAt(1, 7)).isFalse();
        assertThat(service.canRedeemAt(1, 8)).isFalse();
    }

    private static final OpeningHours HOURS = new OpeningHours(
            Map.of(DayOfWeek.MONDAY, List.of(new OpeningHours.Range(LocalTime.of(9, 0), LocalTime.of(18, 0)))),
            Set.of(LocalDate.parse("2027-02-06")));

    private static SaveStoreCommand cn(String regionCode, String phone, PickupSettings pickup) {
        return new SaveStoreCommand(
                null, 1, "余杭店", "文一西路 1 号", "杭州市", "浙江省", null, null, null, null, "余杭区", regionCode, phone, pickup);
    }

    private static void rejected(SaveStoreCommand cmd, String variant) {
        assertThatThrownBy(() -> MerchantService.validate(cmd, true))
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant." + variant);
    }

    @Test
    void chinaStoreNeedsARegionCodeButNoZip() {
        MerchantService.validate(cn("330110", null, null), true);
        rejected(cn(null, null, null), "storeFieldsCn");
        rejected(cn("33011", null, null), "storeFieldsCn");
    }

    @Test
    void pickupNeedsPhoneHoursAndAShippingLocation() {
        MerchantService.validate(
                cn("330110", "0571-1", new PickupSettings(HOURS, HOURS, 9L, true, true, 120, null)), true);
        rejected(
                cn("330110", " ", new PickupSettings(HOURS, null, 9L, true, false, null, null)),
                "storePickupIncomplete");
        rejected(
                cn("330110", "0571-1", new PickupSettings(null, null, 9L, true, false, null, null)),
                "storePickupIncomplete");
        rejected(
                cn("330110", "0571-1", new PickupSettings(HOURS, null, null, true, false, null, null)),
                "storePickupIncomplete");
        rejected(
                cn("330110", "0571-1", new PickupSettings(HOURS, null, 9L, false, true, null, null)),
                "storeSelfPickup");
        OpeningHours late = new OpeningHours(
                Map.of(DayOfWeek.MONDAY, List.of(new OpeningHours.Range(LocalTime.of(17, 0), LocalTime.of(20, 0)))),
                Set.of());
        rejected(
                cn("330110", "0571-1", new PickupSettings(HOURS, late, 9L, true, false, null, null)),
                "storeStaffedHours");
        rejected(
                cn(
                        "330110",
                        "0571-1",
                        new PickupSettings(
                                HOURS, null, 9L, true, false, null, null, java.time.LocalTime.of(23, 0), null)),
                "storeCutoff");
        rejected(cn("330110", "0571-1", new PickupSettings(HOURS, null, 9L, true, false, 0, null)), "storePrepMinutes");
    }

    /** 坐标成对、在中国范围内（经纬度填反会被拦下）；照片最多 3 张、只收上传接口的 key（cn-#151）。 */
    @Test
    void storePlaceIsValidated() {
        String photo = "product/2026/12/1.jpg";
        MerchantService.validate(at("119.978", "30.247", List.of(photo, photo, photo)), true);
        MerchantService.validate(at(null, null, List.of()), true);
        rejected(at("119.978", null, List.of()), "storeLocation");
        rejected(at("30.247", "119.978", List.of()), "storeLocation");
        rejected(at(null, null, List.of(photo, photo, photo, photo)), "storePhotos");
        rejected(at(null, null, List.of("https://evil.example/a.jpg")), "storePhotos");
        rejected(at(null, null, List.of("cs/2026/12/1.jpg")), "storePhotos");
    }

    private static SaveStoreCommand at(String lng, String lat, List<String> photos) {
        return cn(
                "330110",
                "0571-1",
                new PickupSettings(
                        HOURS,
                        null,
                        9L,
                        true,
                        false,
                        null,
                        null,
                        null,
                        null,
                        new com.yuanyuan.merchant.api.MerchantApi.StorePlace(
                                lng == null ? null : new java.math.BigDecimal(lng),
                                lat == null ? null : new java.math.BigDecimal(lat),
                                photos)));
    }

    /** 开通即时配送须有坐标、发货点与配送费；距离递增、费用不递减（cn-#170）。 */
    @Test
    void instantDeliveryNeedsALocationAndOrderedFees() {
        MerchantService.validate(instant("119.978", tiers(3000, "5", 8000, "8")), true);
        MerchantService.validate(instant(null, InstantSettings.OFF), true);
        rejected(instant(null, tiers(3000, "5")), "storeInstantIncomplete");
        rejected(instant("119.978", new InstantSettings(true, null, null, null)), "storeInstantIncomplete");
        rejected(instant("119.978", tiers(8000, "5", 3000, "8")), "storeInstantTiers");
        rejected(instant("119.978", tiers(3000, "8", 8000, "5")), "storeInstantTiers");
        rejected(instant("119.978", tiers(40_000, "5")), "storeInstantTiers");
        rejected(
                instant("119.978", new InstantSettings(true, tiers(3000, "5").tiers(), yuan("-1"), null)),
                "storeInstantMinAmount");
        rejected(instant("119.978", new InstantSettings(true, tiers(3000, "5").tiers(), null, 0)), "storePrepMinutes");
    }

    @Test
    void instantFeeFollowsTheDistance() {
        InstantSettings s = tiers(3000, "5", 8000, "8");
        assertThat(s.feeFor(3000)).contains(yuan("5"));
        assertThat(s.feeFor(3001)).contains(yuan("8"));
        assertThat(s.feeFor(8001)).isEmpty();
        assertThat(s.maxMeters()).isEqualTo(8000);
    }

    private static Money yuan(String v) {
        return Money.of(new java.math.BigDecimal(v), java.util.Currency.getInstance("CNY"));
    }

    private static InstantSettings tiers(Object... metersAndFee) {
        List<InstantTier> out = new java.util.ArrayList<>();
        for (int i = 0; i < metersAndFee.length; i += 2) {
            out.add(new InstantTier((Integer) metersAndFee[i], yuan((String) metersAndFee[i + 1])));
        }
        return new InstantSettings(true, out, null, null);
    }

    private static SaveStoreCommand instant(String lng, InstantSettings settings) {
        SaveStoreCommand c = at(lng, lng == null ? null : "30.247", List.of());
        return new SaveStoreCommand(
                null,
                1,
                c.name(),
                c.address(),
                c.city(),
                c.state(),
                null,
                null,
                null,
                null,
                c.district(),
                c.regionCode(),
                c.phone(),
                c.pickup(),
                settings);
    }

    @Test
    void savedChinaStoreRoundTripsHoursAndAddress() {
        StoreView v = service.saveStore(
                new SaveStoreCommand(
                        null,
                        1,
                        "余杭店",
                        "文一西路 1 号",
                        "杭州市",
                        "浙江省",
                        null,
                        "Asia/Shanghai",
                        null,
                        null,
                        "余杭区",
                        "330110",
                        "0571-1",
                        new PickupSettings(HOURS, HOURS, 9L, true, true, null, "进门左手边货架")),
                true);
        assertThat(v.displayAddress()).isEqualTo("浙江省杭州市余杭区文一西路 1 号");
        assertThat(v.pickup().businessHours()).isEqualTo(HOURS);
        assertThat(v.pickup().selfServiceEnabled()).isTrue();
        assertThat(v.pickup().prepMinutes()).isNull();
    }

    @Test
    void aShippingLocationBelongsToOneStore() {
        when(stores.insert(any(StoreRow.class))).thenThrow(new DuplicateKeyException("uk_warehouse"));
        assertThatThrownBy(() -> service.saveStore(
                        new SaveStoreCommand(null, 1, "A", "1 Main", "Oakland", "CA", "94607", null, null, null)))
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeWarehouseTaken");
    }
}
