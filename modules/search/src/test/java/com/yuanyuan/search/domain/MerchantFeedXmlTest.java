package com.yuanyuan.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.search.domain.MerchantFeedXml.Availability;
import com.yuanyuan.search.domain.MerchantFeedXml.Item;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 商品 feed 文件格式（平台 SPI 计划 K4）：按 Google 商品数据规范的本地规则校验（merchant-feed/rules.json）。 */
class MerchantFeedXmlTest {

    final MerchantFeedValidator validator = new MerchantFeedValidator();

    static Item item(String id) {
        return new Item(
                id,
                "Polarix Polar Breeze 8000 BTU",
                "Quiet operation\nEnergy Star",
                "https://www.example.test/p/polarix-polar-breeze-9?v=" + id
                        + "&utm_source=google_shopping&utm_medium=feed&utm_campaign=gmc_free_listings",
                "https://static.example.test/product/plx.jpg",
                Availability.IN_STOCK,
                Money.usd("199"),
                null,
                "Polarix",
                "036000291452",
                null,
                true,
                "new",
                "Home Appliances > Window AC");
    }

    @Test
    void renderedFeedPassesSpecRules() {
        Item sale = new Item(
                "102",
                "Tower <Fan> & \"Quiet\"",
                "Line\u0001 with control char",
                "https://www.example.test/p/tower-fan-7?v=102&utm_source=google_shopping&utm_medium=feed&utm_campaign=x",
                "https://static.example.test/fan.jpg",
                Availability.OUT_OF_STOCK,
                Money.usd("59.5"),
                Money.usd("49.99"),
                "vsmall",
                null,
                null,
                false,
                "new",
                null);
        byte[] xml = MerchantFeedXml.render("vsmall", "https://www.example.test/", List.of(item("101"), sale));

        assertThat(validator.validate(xml)).isEmpty();
        List<Map<String, String>> items = MerchantFeedValidator.items(xml);
        assertThat(items).hasSize(2);
        assertThat(items.get(0))
                .containsEntry("g:price", "199.00 USD")
                .containsEntry("g:availability", "in_stock")
                .containsEntry("g:gtin", "036000291452")
                .doesNotContainKey("g:identifier_exists")
                .containsEntry("g:product_type", "Home Appliances > Window AC");
        assertThat(items.get(1))
                .containsEntry("title", "Tower <Fan> & \"Quiet\"")
                .containsEntry("description", "Line with control char")
                .containsEntry("g:price", "59.50 USD")
                .containsEntry("g:sale_price", "49.99 USD")
                .containsEntry("g:availability", "out_of_stock")
                .containsEntry("g:identifier_exists", "no")
                .containsEntry("g:brand", "vsmall")
                .doesNotContainKeys("g:gtin", "g:mpn", "g:product_type");
        assertThat(new String(xml, StandardCharsets.UTF_8)).contains("xmlns:g=\"http://base.google.com/ns/1.0\"");
    }

    @Test
    void validatorRejectsSpecViolations() {
        Item bad = new Item(
                "1",
                "x".repeat(151),
                "",
                "http://www.example.test/p/a-1?v=1",
                "http://static.example.test/a.jpg",
                Availability.IN_STOCK,
                new Money(new BigDecimal("12.3456"), Money.USD),
                Money.usd("20"),
                "Brand",
                "036000291452",
                null,
                true,
                "new",
                null);
        // 渲染器会把标题截到 150 字、价格保留两位，所以这里手工构造违规文件验证校验器本身
        String xml = new String(
                        MerchantFeedXml.render("s", "https://s.test/", List.of(bad, bad)), StandardCharsets.UTF_8)
                .replace("<g:availability>in_stock<", "<g:availability>available<")
                .replace("<g:price>12.35 USD<", "<g:price>12.3 dollars<")
                .replace(
                        "<g:gtin>036000291452</g:gtin>",
                        "<g:gtin>0360</g:gtin><g:identifier_exists>no</g:identifier_exists>");
        List<String> errors = validator.validate(xml.getBytes(StandardCharsets.UTF_8));
        assertThat(errors)
                .anyMatch(e -> e.contains("missing description"))
                .anyMatch(e -> e.contains("link must be https"))
                .anyMatch(e -> e.contains("g:image_link must be https"))
                .anyMatch(e -> e.contains("link missing utm_source=google_shopping"))
                .anyMatch(e -> e.contains("g:availability not allowed"))
                .anyMatch(e -> e.contains("g:price bad format"))
                .anyMatch(e -> e.contains("g:gtin bad length"))
                .anyMatch(e -> e.contains("exactly one of identifier_exists"))
                .anyMatch(e -> e.contains("duplicate g:id"));
    }

    @Test
    void titleAndDescriptionAreTruncatedToSpecLimits() {
        Item longOne = new Item(
                "7",
                "t".repeat(400),
                "d".repeat(6000),
                "https://www.example.test/p/a-1?v=7&utm_source=google_shopping&utm_medium=feed",
                "https://static.example.test/a.jpg",
                Availability.IN_STOCK,
                Money.usd("1"),
                null,
                "b",
                null,
                null,
                false,
                "new",
                null);
        byte[] xml = MerchantFeedXml.render("s", "https://s.test/", List.of(longOne));
        assertThat(validator.validate(xml)).isEmpty();
        assertThat(MerchantFeedValidator.items(xml).getFirst().get("title")).hasSize(150);
    }

    @Test
    void gtinChecksLengthAndCheckDigit() {
        assertThat(Gtins.normalize("036000291452")).isEqualTo("036000291452"); // UPC-A
        assertThat(Gtins.normalize(" 4006381333931 ")).isEqualTo("4006381333931"); // EAN-13
        assertThat(Gtins.normalize("96385074")).isEqualTo("96385074"); // EAN-8
        assertThat(Gtins.normalize("10036000291459")).isEqualTo("10036000291459"); // GTIN-14
        assertThat(Gtins.normalize("036000291453")).isNull(); // 校验位错
        assertThat(Gtins.normalize("0360002914")).isNull(); // 位数不对
        assertThat(Gtins.normalize("00000000")).isNull(); // 占位
        assertThat(Gtins.normalize("ABC000291452")).isNull();
        assertThat(Gtins.normalize(null)).isNull();
    }
}
