package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.infrastructure.UserAddressMapper;
import com.yuanyuan.user.infrastructure.UserAddressRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 地址簿 ZIP 与州一致性（变更 iteration-5 #732–#733，UAT E12）。 */
class BuyerAddressZipStateTest {

    final UserAddressMapper addresses = mock(UserAddressMapper.class);
    final AddressVerifier verifier = mock(AddressVerifier.class);
    final ShippingZoneQueryApi zones = mock(ShippingZoneQueryApi.class);
    final BuyerService buyers = new BuyerService(
            mock(UserMapper.class),
            addresses,
            verifier,
            zones,
            Clock.fixed(Instant.parse("2026-11-12T00:00:00Z"), ZoneOffset.UTC));

    static BuyerApi.Address address(String region, String zip) {
        return new BuyerApi.Address(
                "Ann", "+14155550101", "US", region, "San Francisco", "417 Montgomery St", null, zip);
    }

    static BuyerApi.SaveAddressCommand create(BuyerApi.Address a) {
        return new BuyerApi.SaveAddressCommand(null, a, false, false, null);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> fields(Throwable e) {
        return (Map<String, Object>) ((BizException) e).details().get("fields");
    }

    @Test
    void createRejectsZipOutsideSelectedState() {
        when(zones.stateOfZip("10001")).thenReturn("NY");
        assertThatThrownBy(() -> buyers.saveAddress(7L, create(address("CA", "10001"))))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    assertThat(((BizException) e).code()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.code());
                    assertThat(fields(e))
                            .containsOnlyKeys("postalCode")
                            .containsEntry("postalCode", "This ZIP code isn't in CA. Check the ZIP code and state.");
                });
        verify(addresses, never()).insert(any(UserAddressRow.class));
    }

    @Test
    void updateAndVerifyAlsoReject() {
        when(zones.stateOfZip(startsWith("100"))).thenReturn("NY");
        assertThatThrownBy(() -> buyers.saveAddress(
                        7L, new BuyerApi.SaveAddressCommand(99L, address("ca", "10001"), false, false, 1)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(fields(e)).containsKey("postalCode"));
        assertThatThrownBy(() -> buyers.verifyAddress(address("CA", "10001-1234")))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(fields(e)).containsKey("postalCode"));
        verify(verifier, never()).verify(any());
    }

    @Test
    void matchingOrUnknownPrefixIsAccepted() {
        when(zones.stateOfZip("94104")).thenReturn("CA");
        when(zones.stateOfZip("00000")).thenReturn(null);
        doAnswer(inv -> {
                    ((UserAddressRow) inv.getArgument(0)).id = 501L;
                    return 1;
                })
                .when(addresses)
                .insert(any(UserAddressRow.class));
        BuyerApi.AddressView saved = buyers.saveAddress(7L, create(address("CA", "94104")));
        assertThat(saved.address().region()).isEqualTo("CA");
        // 种子表没有的前缀不误拒
        BuyerApi.AddressView unknown = buyers.saveAddress(7L, create(address("CA", "00000")));
        assertThat(unknown.address().postalCode()).isEqualTo("00000");
    }

    @Test
    void malformedInputReportsFormatErrorsWithoutZipLookup() {
        assertThatThrownBy(() -> buyers.saveAddress(7L, create(address("California", "9410"))))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(fields(e)).containsKeys("region", "postalCode"));
        verify(zones, never()).stateOfZip(any());
    }

    /** 存量不一致的地址：结算取快照时不拦（#733）。 */
    @Test
    void existingMismatchedAddressStillUsableForOrders() {
        UserAddressRow row = new UserAddressRow();
        row.id = 88L;
        row.userId = 7L;
        row.deleted = false;
        row.receiverName = "Ann";
        row.phone = "+14155550101";
        row.country = "US";
        row.region = "CA";
        row.city = "New York";
        row.addressLine1 = "1 Broadway";
        row.postalCode = "10001";
        when(addresses.selectById(88L)).thenReturn(row);
        BuyerApi.AddressSnapshot snap = buyers.addressForOrder(7L, 88L);
        assertThat(snap.address().postalCode()).isEqualTo("10001");
        verify(zones, never()).stateOfZip(any());
        assertThat(List.of(snap.address().region())).containsExactly("CA");
    }
}
