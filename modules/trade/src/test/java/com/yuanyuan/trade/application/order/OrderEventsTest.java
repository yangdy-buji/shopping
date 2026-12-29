package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** OrderCompleted 等事件的行带标签与属性快照（专题 §9.4，变更 iteration-5 #503）。 */
class OrderEventsTest {

    private static OrderItemRow item() {
        OrderItemRow i = new OrderItemRow();
        i.orderNo = "S1";
        i.itemId = 1L;
        i.itemType = "GOODS";
        i.offerId = 2L;
        i.productId = 3L;
        i.title = "T";
        i.quantity = BigDecimal.ONE;
        i.unitPrice = BigDecimal.ONE;
        i.payAmount = BigDecimal.ONE;
        return i;
    }

    @Test
    void linesCarryTagsAndAttrs() {
        OrderItemRow i = item();
        i.tags = "{\"plat.oversize\":\"true\"}";
        i.extAttrs = "{\"plat.packing_slip\":\"GIFT\"}";
        OrderLineBrief b = OrderEvents.lines(List.of(i)).getFirst();
        assertThat(b.tags()).containsEntry("plat.oversize", "true");
        assertThat(b.extAttrs()).containsEntry("plat.packing_slip", "GIFT");
    }

    @Test
    void itemsWithoutSnapshotsGiveEmptyMaps() {
        OrderLineBrief b = OrderEvents.lines(List.of(item())).getFirst();
        assertThat(b.tags()).isEmpty();
        assertThat(b.extAttrs()).isEmpty();
    }

    /** 部署前落库、未投递完的事件没有 tags 字段：worker 补投时要能读出，消费方当空处理。 */
    @Test
    void oldEventJsonWithoutTagsStillDeserializes() {
        OrderLineBrief b = JsonMapper.builder().build().readValue("""
                {"orderNo":"S1","itemId":1,"itemType":"GOODS","parentItemId":null,"offerId":2,"productId":3,
                 "title":"T","image":null,"quantity":null,"unitPrice":null,"payAmount":null,"extAttrs":{}}""", OrderLineBrief.class);
        assertThat(b.tags()).isNull();
        assertThat(b.tagsOrEmpty()).isEqualTo(Map.of());
    }

    /** 旧订单的商品快照没有类目、甚至缺其他字段，发事件时按没有类目处理（变更 iteration-5 #1063）。 */
    @Test
    void categoryIsOptionalInOldSnapshots() {
        assertThat(OrderEvents.categoryId(null)).isNull();
        assertThat(OrderEvents.categoryId("{}")).isNull();
        assertThat(OrderEvents.categoryId("{\"productId\":7,\"brand\":\"x\"}")).isNull();
        assertThat(OrderEvents.categoryId("{\"productId\":7,\"categoryId\":88}"))
                .isEqualTo(88L);
    }
}
