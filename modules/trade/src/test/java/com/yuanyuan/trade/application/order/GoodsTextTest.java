package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 微信看到的商品描述（cn-#128）：标题、规格去重、数量、超长缩写、对账单分隔符。 */
class GoodsTextTest {

    private static OrderItemRow item(String title, String qty, String... specs) {
        OrderItemRow i = new OrderItemRow();
        i.title = title;
        i.itemType = "GOODS";
        i.quantity = new BigDecimal(qty);
        i.saleAttrs = TradeJson.write(
                java.util.Arrays.stream(specs).map(v -> new SaleAttr("", v)).toList());
        return i;
    }

    @Test
    void joinsTitleSpecAndQuantity() {
        assertThat(GoodsText.ofOrder(List.of(item("保温杯", "2.000", "白色", "500ml"), item("雨伞", "1"))))
                .isEqualTo("保温杯 白色 500ml ×2；雨伞 ×1");
    }

    @Test
    void specAlreadyInTheTitleIsNotRepeated() {
        assertThat(GoodsText.ofOrder(List.of(item("保温杯 白色", "1", "白色")))).isEqualTo("保温杯 白色 ×1");
    }

    @Test
    void unreadableSpecsAreSkipped() {
        OrderItemRow i = item("保温杯", "1");
        i.saleAttrs = "{broken";
        assertThat(GoodsText.ofOrder(List.of(i))).isEqualTo("保温杯 ×1");
    }

    @Test
    void giftsAndAttachedServicesAreLeftOutUnlessNothingElse() {
        OrderItemRow gift = item("赠品杯垫", "1");
        gift.itemType = "GIFT";
        OrderItemRow service = item("上门安装", "1");
        service.itemType = "SERVICE";
        service.parentItemId = 11L;
        assertThat(GoodsText.ofOrder(List.of(gift, service, item("书柜", "1")))).isEqualTo("书柜 ×1");
        assertThat(GoodsText.ofOrder(List.of(gift))).isEqualTo("赠品杯垫 ×1");
    }

    @Test
    void tooLongFallsBackToTheFirstItemWithinTheLimit() {
        String several = GoodsText.ofOrder(List.of(item("😀".repeat(130), "2"), item("雨伞", "1")));
        assertThat(several).startsWith("😀").endsWith(" ×2 等2种商品");
        assertThat(several.codePointCount(0, several.length())).isEqualTo(120);
        String single = GoodsText.ofOrder(List.of(item("杯".repeat(130), "3")));
        assertThat(single).hasSize(120).endsWith(" ×3");
    }

    /** 微信对账单按半角逗号分列、字段以反引号开头，商品名里不能带。 */
    @Test
    void billSeparatorsAndLineBreaksAreReplaced() {
        assertThat(GoodsText.ofOrder(List.of(item("杯子,`大号\n蓝色", "1")))).isEqualTo("杯子， 大号 蓝色 ×1");
    }

    @Test
    void noUsableTitleGivesNull() {
        assertThat(GoodsText.ofOrder(List.of())).isNull();
        assertThat(GoodsText.ofOrder(List.of(item(" ", "1")))).isNull();
    }
}
