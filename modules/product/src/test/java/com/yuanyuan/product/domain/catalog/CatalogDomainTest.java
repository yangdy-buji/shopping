package com.yuanyuan.product.domain.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ServiceSpec;
import com.yuanyuan.product.api.VariantAttr;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CatalogDomainTest {

    @Test
    void gtinNormalizesToFourteenDigitsAndChecksCheckDigit() {
        assertThat(Gtins.normalize("036000291452")).isEqualTo("00036000291452"); // UPC-A
        assertThat(Gtins.normalize("4006381333931")).isEqualTo("04006381333931"); // EAN-13
        assertThat(Gtins.normalize("9638-5074")).isEqualTo("00000096385074"); // EAN-8 带连字符
        assertThat(Gtins.normalize(" ")).isNull();
        assertThat(Gtins.isValid("036000291453")).isFalse();
        assertThat(Gtins.isValid("12345")).isFalse();
        assertThatThrownBy(() -> Gtins.normalize("abc"))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo("PRODUCT_GTIN_INVALID");
    }

    @Test
    void slugAndVariantKey() {
        assertThat(CatalogRules.slug("Apple iPhone 16 Pro (Black, 256GB)", "p"))
                .isEqualTo("apple-iphone-16-pro-black-256gb");
        assertThat(CatalogRules.slug("Café Crème", "p")).isEqualTo("cafe-creme");
        assertThat(CatalogRules.slug("空调", "p-1")).isEqualTo("p-1");
        assertThat(CatalogRules.slug("a".repeat(200), "p")).hasSize(120);
        assertThat(CatalogRules.variantKey(List.of(new VariantAttr(9, 2, "256GB"), new VariantAttr(3, 7, "Black"))))
                .isEqualTo("3:7|9:2");
        assertThat(CatalogRules.variantKey(null)).isEqualTo("default");
    }

    @Test
    void categoryDepthAndProductTransitions() {
        assertThat(CatalogRules.childLevel(2)).isEqualTo(3);
        assertThatThrownBy(() -> CatalogRules.childLevel(3))
                .hasFieldOrPropertyWithValue("code", "PRODUCT_CATEGORY_DEPTH");
        assertThat(CatalogRules.retire(ProductStatus.ACTIVE)).isEqualTo(ProductStatus.RETIRED);
        assertThatThrownBy(() -> CatalogRules.retire(ProductStatus.BLOCKED))
                .hasFieldOrPropertyWithValue("code", "PRODUCT_ILLEGAL_STATE");
        assertThat(CatalogRules.block(ProductStatus.RETIRED)).isEqualTo(ProductStatus.BLOCKED);
        assertThatThrownBy(() -> CatalogRules.block(ProductStatus.BLOCKED)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> CatalogRules.requireEditable(ProductStatus.RETIRED))
                .isInstanceOf(BizException.class);
        CatalogRules.requireEditable(ProductStatus.ACTIVE);
    }

    @Test
    void lowerPrioritySourceCannotOverwrite() {
        CatalogRules.requireCanOverwrite(DataSource.SELLER, DataSource.PLATFORM);
        CatalogRules.requireCanOverwrite(DataSource.PLATFORM, DataSource.PLATFORM);
        assertThatThrownBy(() -> CatalogRules.requireCanOverwrite(DataSource.BRAND, DataSource.PLATFORM))
                .hasFieldOrPropertyWithValue("code", "PRODUCT_SOURCE_PRIORITY");
    }

    @Test
    void matchingScores() {
        assertThat(ProductMatching.normalizeModel("MK-2a 3")).isEqualTo("MK2A3");
        assertThat(ProductMatching.modelScore(Map.of(), Map.of())).isEqualByComparingTo("0.90");
        assertThat(ProductMatching.modelScore(Map.of(1L, "8000", 2L, "WHITE"), Map.of(1L, "8000", 2L, "BLACK")))
                .isEqualByComparingTo("0.95");
        assertThat(ProductMatching.modelScore(Map.of(1L, "8000"), Map.of(1L, "8000")))
                .isEqualByComparingTo("0.99");
        assertThat(ProductMatching.fuzzyScore("window air conditioner 8000", "Window Air Conditioner 8000 BTU"))
                .isEqualByComparingTo("0.64");
        assertThat(ProductMatching.fuzzyScore("", "x")).isEqualByComparingTo("0");
        assertThat(ProductMatching.fuzzyScore(null, "anything")).isEqualByComparingTo("0");
    }

    @Test
    void serviceSpecAppliesToCategoryAndRanges() {
        ServiceSpec spec = new ServiceSpec(
                ServiceType.INSTALL,
                Set.of(10L),
                List.of(new ServiceSpec.AttrRange(5, null, new BigDecimal("12000"))),
                true,
                false);
        assertThat(spec.appliesTo(10, Map.of(5L, new BigDecimal("8000")))).isTrue();
        assertThat(spec.appliesTo(10, Map.of(5L, new BigDecimal("15000")))).isFalse();
        assertThat(spec.appliesTo(10, Map.of())).isFalse();
        assertThat(spec.appliesTo(11, Map.of(5L, new BigDecimal("8000")))).isFalse();
        assertThat(new ServiceSpec(ServiceType.ASSEMBLY, null, null, false, false).appliesTo(1, Map.of()))
                .isTrue();
    }
}
