package com.yuanyuan.web.admin.trade;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.api.ReceiverSnapshot;
import org.junit.jupiter.api.Test;

/** 后台订单详情的收货地址一行（cn-trial 走查 2026-12-14：中国地址原来按美国顺序拼、缺省份，邮编为空时页面显示 null）。 */
class OrderReceiverAddressTest {

    static ReceiverSnapshot cn(String state, String city, String zip) {
        return new ReceiverSnapshot(
                "测试买家",
                "13900000000",
                null,
                "文三路 100 号",
                "1 幢 101 室",
                city,
                state,
                zip,
                "CN",
                true,
                false,
                false,
                true,
                "h",
                "西湖区",
                "330106");
    }

    @Test
    void chinaAddressReadsProvinceCityDistrictStreet() {
        assertThat(OrderAdminController.address(cn("浙江省", "杭州市", null))).isEqualTo("浙江省 杭州市 西湖区 文三路 100 号 1 幢 101 室");
        assertThat(OrderAdminController.address(cn("上海市", "上海市", null))).startsWith("上海市 西湖区");
        assertThat(OrderAdminController.receiver(cn("浙江省", "杭州市", null), true).zip())
                .isNull();
    }

    @Test
    void usAddressIsUnchanged() {
        ReceiverSnapshot us = new ReceiverSnapshot(
                "Ann",
                "4155550123",
                "ann@example.test",
                "1 Main",
                null,
                "Austin",
                "TX",
                "73301",
                "US",
                true,
                false,
                false,
                true,
                "h");
        assertThat(OrderAdminController.address(us)).isEqualTo("1 Main, Austin");
        assertThat(OrderAdminController.receiver(us, false).address()).isEqualTo("***");
    }
}
