package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.infrastructure.TradeJson;
import org.junit.jupiter.api.Test;

/** 中国地址的区县与区划代码经下单快照带到履约（设计 §5.5，变更 cn-#24）；旧快照 JSON 没有这两个键时读出为空。 */
class ReceiverRegionHopTest {

    @Test
    void fulfillCommandCarriesDistrictAndRegionCode() {
        ReceiverSnapshot cn = new ReceiverSnapshot(
                "张三",
                "13800138000",
                null,
                "文三路 1 号",
                null,
                "杭州市",
                "浙江省",
                "310000",
                "CN",
                true,
                false,
                false,
                null,
                "h",
                "西湖区",
                "330106");
        var dto = FulfillCommands.address(cn);
        assertThat(dto.state()).isEqualTo("浙江省");
        assertThat(dto.district()).isEqualTo("西湖区");
        assertThat(dto.regionCode()).isEqualTo("330106");

        ReceiverSnapshot us = new ReceiverSnapshot(
                "A",
                "4155550100",
                null,
                "417 Montgomery St",
                null,
                "San Francisco",
                "CA",
                "94104",
                "US",
                true,
                false,
                false,
                null,
                "h");
        assertThat(FulfillCommands.address(us).district()).isNull();
        assertThat(FulfillCommands.address(us).regionCode()).isNull();
    }

    @Test
    void oldSnapshotJsonWithoutRegionKeysStillReadsAndRoundTrips() {
        String old =
                "{\"name\":\"A\",\"phone\":\"4155550100\",\"line1\":\"417 Montgomery St\",\"city\":\"San Francisco\","
                        + "\"state\":\"CA\",\"zip\":\"94104\",\"country\":\"US\",\"verified\":true,\"poBox\":false,"
                        + "\"military\":false,\"normalizedHash\":\"h\"}";
        ReceiverSnapshot r = TradeJson.read(old, ReceiverSnapshot.class);
        assertThat(r.state()).isEqualTo("CA");
        assertThat(r.district()).isNull();
        assertThat(r.regionCode()).isNull();

        ReceiverSnapshot cn = new ReceiverSnapshot(
                "张三",
                "13800138000",
                null,
                "文三路 1 号",
                null,
                "杭州市",
                "浙江省",
                null,
                "CN",
                true,
                false,
                false,
                null,
                "h",
                "西湖区",
                "330106");
        assertThat(TradeJson.read(TradeJson.write(cn), ReceiverSnapshot.class)).isEqualTo(cn);
    }
}
