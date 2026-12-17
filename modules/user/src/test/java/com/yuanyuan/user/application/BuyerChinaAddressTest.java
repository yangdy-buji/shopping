package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.api.GeoRegionApi;
import com.yuanyuan.user.api.GeoRegionApi.RegionPath;
import com.yuanyuan.user.infrastructure.UserAddressMapper;
import com.yuanyuan.user.infrastructure.UserAddressRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.i18n.LocaleContextHolder;

/** 中国站地址簿（设计 §5.5，变更 cn-#24）：按行政区划补齐省市区、手机号 11 位、只收中国地址，不调外部地址校验。 */
class BuyerChinaAddressTest {

    final UserAddressMapper addresses = mock(UserAddressMapper.class);
    final AddressVerifier verifier = mock(AddressVerifier.class);
    final GeoRegionApi geo = mock(GeoRegionApi.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC);
    final BuyerService cnSite = new BuyerService(
            mock(UserMapper.class), addresses, verifier, mock(ShippingZoneQueryApi.class), geo, clock, "CN");
    final BuyerService usSite = new BuyerService(
            mock(UserMapper.class), addresses, verifier, mock(ShippingZoneQueryApi.class), geo, clock, "US");

    static BuyerApi.Address input(String phone, String regionCode, String postal) {
        // 前端传来的省市区名称不可信，以区划代码为准
        return new BuyerApi.Address("张三", phone, null, "乱写省", "乱写市", "文三路 478 号", null, postal, "乱写区", regionCode);
    }

    {
        doAnswer(inv -> {
                    ((UserAddressRow) inv.getArgument(0)).id = 42L;
                    return 1;
                })
                .when(addresses)
                .insert(any(UserAddressRow.class));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> fields(Throwable e) {
        return (Map<String, Object>) ((BizException) e).details().get("fields");
    }

    @Test
    void saveFillsNamesFromTheRegionCodeAndNormalizesThePhone() {
        when(geo.path("330106")).thenReturn(Optional.of(new RegionPath("330106", "浙江省", "杭州市", "西湖区", true, true)));
        BuyerApi.AddressView v = cnSite.saveAddress(
                7L,
                new BuyerApi.SaveAddressCommand(null, input("+86 138-0013-8000", "330106", ""), false, false, null));
        ArgumentCaptor<UserAddressRow> row = ArgumentCaptor.forClass(UserAddressRow.class);
        verify(addresses).insert(row.capture());
        assertThat(row.getValue().country).isEqualTo("CN");
        assertThat(row.getValue().region).isEqualTo("浙江省");
        assertThat(row.getValue().city).isEqualTo("杭州市");
        assertThat(row.getValue().district).isEqualTo("西湖区");
        assertThat(row.getValue().regionCode).isEqualTo("330106");
        assertThat(row.getValue().phone).isEqualTo("13800138000");
        assertThat(row.getValue().postalCode).isNull();
        assertThat(v.address().district()).isEqualTo("西湖区");
        verify(verifier, never()).verify(any());
    }

    @Test
    void municipalityWithoutPrefectureLevelUsesTheProvinceAsCity() {
        when(geo.path("110101")).thenReturn(Optional.of(new RegionPath("110101", "北京市", "北京市", "东城区", true, true)));
        BuyerApi.AddressVerifyResult r = cnSite.verifyAddress(input("13800138000", "110101", "100010"));
        assertThat(r.deliverable()).isTrue();
        assertThat(r.skipped()).isFalse();
        assertThat(r.suggested().region()).isEqualTo("北京市");
        assertThat(r.suggested().city()).isEqualTo("北京市");
        assertThat(r.suggested().district()).isEqualTo("东城区");
        verify(verifier, never()).verify(any());
    }

    @Test
    void rejectsUnknownNonLeafOrDisabledRegionsBadPhonesAndPostalCodes() {
        when(geo.path("330100")).thenReturn(Optional.of(new RegionPath("330100", "浙江省", "杭州市", null, false, true)));
        when(geo.path("330199")).thenReturn(Optional.of(new RegionPath("330199", "浙江省", "杭州市", "撤销区", true, false)));
        for (String code : new String[] {"999999", "330100", "330199", "33A106"}) {
            assertThatThrownBy(() -> cnSite.verifyAddress(input("13800138000", code, null)))
                    .isInstanceOf(BizException.class)
                    .satisfies(e -> assertThat(fields(e)).containsOnlyKeys("regionCode"));
        }
        when(geo.path("330106")).thenReturn(Optional.of(new RegionPath("330106", "浙江省", "杭州市", "西湖区", true, true)));
        assertThatThrownBy(() -> cnSite.verifyAddress(input("+14155550101", "330106", "94107")))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(fields(e)).containsOnlyKeys("phone", "postalCode"));
    }

    /** 超过列长给字段错误（cn-#75），不等到写库时报 500；按字符算，正好到上限可以保存。 */
    @Test
    void rejectsNamesAndLinesLongerThanTheColumn() {
        when(geo.path("330106")).thenReturn(Optional.of(new RegionPath("330106", "浙江省", "杭州市", "西湖区", true, true)));
        BuyerApi.Address tooLong = new BuyerApi.Address(
                "张".repeat(129), "13800138000", null, "", "", "路".repeat(256), "楼".repeat(256), null, "", "330106");
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        try {
            assertThatThrownBy(() ->
                            cnSite.saveAddress(7L, new BuyerApi.SaveAddressCommand(null, tooLong, false, false, null)))
                    .isInstanceOf(BizException.class)
                    .satisfies(e -> assertThat(fields(e))
                            .containsOnlyKeys("receiverName", "line1", "line2")
                            .containsEntry("line1", "不能超过 255 个字符。"));
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
        BuyerApi.Address atLimit = new BuyerApi.Address(
                "张".repeat(128), "13800138000", null, "", "", "路".repeat(255), null, null, "", "330106");
        assertThat(cnSite.saveAddress(7L, new BuyerApi.SaveAddressCommand(null, atLimit, false, false, null))
                        .address()
                        .line1())
                .hasSize(255);
    }

    @Test
    void eachSiteAcceptsOnlyItsOwnCountry() {
        BuyerApi.Address us = new BuyerApi.Address(
                "Ann", "+14155550101", "US", "CA", "San Francisco", "417 Montgomery St", null, "94104");
        assertThatThrownBy(() -> cnSite.verifyAddress(us))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(fields(e))
                        .containsEntry("country", "We currently ship within mainland China only."));
        BuyerApi.Address cn =
                new BuyerApi.Address("张三", "13800138000", "CN", "浙江省", "杭州市", "文三路 478 号", null, null, "西湖区", "330106");
        assertThatThrownBy(() -> usSite.verifyAddress(cn))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(fields(e))
                        .containsEntry("country", "We currently ship within the United States only."));
    }

    @Test
    void fieldErrorsFollowTheRequestLocale() {
        when(geo.path("330106")).thenReturn(Optional.of(new RegionPath("330106", "浙江省", "杭州市", "西湖区", true, true)));
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        try {
            assertThatThrownBy(() -> cnSite.verifyAddress(input("12345", "330106", null)))
                    .isInstanceOf(BizException.class)
                    .satisfies(e -> assertThat(fields(e)).containsEntry("phone", "请填写 11 位中国大陆手机号。"));
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
        assertThatThrownBy(() -> cnSite.verifyAddress(input("12345", "330106", null)))
                .satisfies(e -> assertThat(fields(e))
                        .containsEntry("phone", "Enter an 11-digit mainland China mobile number."));
    }

    @Test
    void usAddressesNeverCarryChinaFields() {
        BuyerApi.Address us = new BuyerApi.Address(
                "Ann", "+14155550101", null, "ca", "San Francisco", "417 Montgomery St", null, "94104", "x", "330106");
        usSite.saveAddress(7L, new BuyerApi.SaveAddressCommand(null, us, false, false, null));
        ArgumentCaptor<UserAddressRow> row = ArgumentCaptor.forClass(UserAddressRow.class);
        verify(addresses).insert(row.capture());
        assertThat(row.getValue().country).isEqualTo("US");
        assertThat(row.getValue().region).isEqualTo("CA");
        assertThat(row.getValue().district).isNull();
        assertThat(row.getValue().regionCode).isNull();
    }
}
