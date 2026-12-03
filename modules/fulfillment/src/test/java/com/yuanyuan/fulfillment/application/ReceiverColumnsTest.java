package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** 发货单收件列与收件密文的中国地址（设计 §5.5，变更 cn-#24）：省、区县、区划代码各自落列；美国地址与原来一致。 */
class ReceiverColumnsTest {

    private static final PostalAddressDto CN =
            new PostalAddressDto("张三", null, "文三路 1 号", null, "杭州市", "浙江省", null, "CN", "13800138000", "西湖区", "330106");
    private static final PostalAddressDto US = new PostalAddressDto(
            "A", null, "417 Montgomery St", null, "San Francisco", "ca", "94104", "US", "4155550100");

    @Test
    void chinaAddressWritesProvinceDistrictAndRegionColumns() {
        DeliveryOrderRow d = new DeliveryOrderRow();
        FulfillmentStore.ReceiverColumns.of(CN).applyTo(d);
        assertThat(d.receiverState).isEmpty();
        assertThat(d.receiverProvince).isEqualTo("浙江省");
        assertThat(d.receiverCity).isEqualTo("杭州市");
        assertThat(d.receiverDistrict).isEqualTo("西湖区");
        assertThat(d.receiverRegionCode).isEqualTo("330106");
        assertThat(d.receiverZip).isEmpty();
        assertThat(DeliveryQueries.destination(d)).isEqualTo("浙江省 杭州市 西湖区");

        d.receiverProvince = "北京市";
        d.receiverCity = "北京市";
        d.receiverDistrict = "东城区";
        assertThat(DeliveryQueries.destination(d)).isEqualTo("北京市 东城区");
    }

    @Test
    void usAddressKeepsTheOriginalColumns() {
        DeliveryOrderRow d = new DeliveryOrderRow();
        FulfillmentStore.ReceiverColumns.of(US).applyTo(d);
        assertThat(d.receiverState).isEqualTo("CA");
        assertThat(d.receiverZip).isEqualTo("94104");
        assertThat(d.receiverProvince).isEmpty();
        assertThat(d.receiverDistrict).isEmpty();
        assertThat(d.receiverRegionCode).isNull();
        assertThat(DeliveryQueries.destination(d)).isEqualTo("San Francisco, CA");
    }

    @Test
    void encryptedSnapshotRoundTripsRegionAndKeepsUsShape() {
        StoreFixture f = new StoreFixture();
        when(f.cipher.encrypt(any())).thenAnswer(i -> i.getArgument(0));
        when(f.cipher.decrypt(any())).thenAnswer(i -> i.getArgument(0));

        assertThat(f.store.decrypt(f.store.encrypt(CN, null)).address()).isEqualTo(CN);

        byte[] us = f.store.encrypt(US, "a@example.com");
        assertThat(new String(us, StandardCharsets.UTF_8))
                .doesNotContain("district")
                .doesNotContain("regionCode");
        assertThat(f.store.decrypt(us).address()).isEqualTo(US);
    }
}
