package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.selection.domain.HardFilters.BrandRisk;
import com.yuanyuan.selection.domain.HardFilters.Facts;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 硬过滤（平台 SPI X2 验收：五条各一例 + 通过例，原因码稳定）。 */
class HardFiltersTest {

    static final HardFilters.Limits LIMITS = new HardFilters.Limits(Set.of(900L), 50, 8, 2268, "457x356x254");

    static Facts pass() {
        return new Facts(
                Set.of(10L, 11L),
                null,
                Set.of(),
                List.of(),
                BrandRisk.NONE,
                true,
                new BigDecimal("0.35"),
                Optional.of(120L),
                Optional.of(6),
                400,
                "200x100x50",
                "Portable Neck Fan",
                "https://img.example.com/1.jpg",
                true,
                false);
    }

    static Facts with(java.util.function.UnaryOperator<Object[]> change) {
        Facts f = pass();
        Object[] a = {
            f.categoryPath(),
            f.restrictedType(),
            f.categoryFlags(),
            f.brandWordHits(),
            f.aiBrandRisk(),
            f.meetsMarginFloor(),
            f.marginRate(),
            f.stock(),
            f.fastestMaxDays(),
            f.weightGrams(),
            f.dimsMm(),
            f.title(),
            f.mainImage(),
            f.hasPrice(),
            f.hasBrand()
        };
        a = change.apply(a);
        @SuppressWarnings("unchecked")
        Facts out = new Facts(
                (Set<Long>) a[0],
                (String) a[1],
                (Set<String>) a[2],
                (List<String>) a[3],
                (BrandRisk) a[4],
                (Boolean) a[5],
                (BigDecimal) a[6],
                (Optional<Long>) a[7],
                (Optional<Integer>) a[8],
                (Integer) a[9],
                (String) a[10],
                (String) a[11],
                (String) a[12],
                (Boolean) a[13],
                (Boolean) a[14]);
        return out;
    }

    static List<String> codes(Facts f) {
        return HardFilters.check(f, LIMITS).codes();
    }

    @Test
    void passingCandidateHasNoHitsButNotesForMissingBrand() {
        HardFilters.Outcome o = HardFilters.check(pass(), LIMITS);
        assertThat(o.passed()).isTrue();
        assertThat(o.notes()).containsExactly(HardFilters.NOTE_NO_BRAND_DECLARE);
    }

    @Test
    void categoryRestricted() {
        assertThat(codes(with(a -> {
                    a[0] = Set.of(900L, 901L);
                    return a;
                })))
                .containsExactly(HardFilters.CATEGORY_RESTRICTED);
        assertThat(codes(with(a -> {
                    a[1] = "FOOD";
                    return a;
                })))
                .containsExactly(HardFilters.CATEGORY_RESTRICTED);
        assertThat(codes(with(a -> {
                    a[2] = Set.of("CHILDREN");
                    return a;
                })))
                .as("needs certification")
                .containsExactly(HardFilters.CATEGORY_RESTRICTED);
        assertThat(codes(with(a -> {
                    a[2] = Set.of("PROP65");
                    return a;
                })))
                .as("a warning flag alone is not a block")
                .isEmpty();
    }

    @Test
    void brandOrIpFromWordsOrAiScreen() {
        assertThat(codes(with(a -> {
                    a[3] = List.of("Stanley");
                    return a;
                })))
                .containsExactly(HardFilters.BRAND_IP);
        assertThat(codes(with(a -> {
                    a[4] = BrandRisk.POSSIBLE;
                    return a;
                })))
                .as("AI 判「可能」即淘汰")
                .containsExactly(HardFilters.BRAND_IP);
        HardFilters.Outcome unchecked = HardFilters.check(
                with(a -> {
                    a[4] = BrandRisk.UNCHECKED;
                    return a;
                }),
                LIMITS);
        assertThat(unchecked.passed()).isTrue();
        assertThat(unchecked.notes()).contains(HardFilters.NOTE_BRAND_UNCHECKED);
    }

    @Test
    void marginBelowFloor() {
        assertThat(codes(with(a -> {
                    a[5] = false;
                    a[6] = new BigDecimal("0.21");
                    return a;
                })))
                .containsExactly(HardFilters.MARGIN_BELOW_FLOOR);
    }

    @Test
    void stockAndDelivery() {
        assertThat(codes(with(a -> {
                    a[7] = Optional.of(49L);
                    return a;
                })))
                .containsExactly(HardFilters.STOCK_INSUFFICIENT);
        assertThat(codes(with(a -> {
                    a[7] = Optional.of(50L);
                    return a;
                })))
                .as("the threshold itself passes")
                .isEmpty();
        assertThat(codes(with(a -> {
                    a[7] = Optional.empty();
                    return a;
                })))
                .containsExactly(HardFilters.STOCK_INSUFFICIENT);
        assertThat(codes(with(a -> {
                    a[8] = Optional.empty();
                    return a;
                })))
                .containsExactly(HardFilters.DELIVERY_TOO_SLOW);
        assertThat(codes(with(a -> {
                    a[8] = Optional.of(9);
                    return a;
                })))
                .containsExactly(HardFilters.DELIVERY_TOO_SLOW);
    }

    @Test
    void parcelOversize() {
        assertThat(codes(with(a -> {
                    a[9] = 2269;
                    return a;
                })))
                .containsExactly(HardFilters.PARCEL_OVERSIZE);
        assertThat(codes(with(a -> {
                    a[10] = "500x100x100";
                    return a;
                })))
                .containsExactly(HardFilters.PARCEL_OVERSIZE);
        assertThat(codes(with(a -> {
                    a[10] = "100x450x300";
                    return a;
                })))
                .as("dimensions are compared sorted (450 ≤ 457, 300 ≤ 356, 100 ≤ 254)")
                .isEmpty();
        HardFilters.Outcome unknown = HardFilters.check(
                with(a -> {
                    a[9] = 0;
                    a[10] = "";
                    return a;
                }),
                LIMITS);
        assertThat(unknown.passed()).isTrue();
        assertThat(unknown.notes()).contains(HardFilters.NOTE_PARCEL_UNKNOWN);
    }

    @Test
    void feedRequiredFields() {
        assertThat(codes(with(a -> {
                    a[12] = "";
                    return a;
                })))
                .containsExactly(HardFilters.FEED_INCOMPLETE);
        assertThat(codes(with(a -> {
                    a[13] = false;
                    return a;
                })))
                .containsExactly(HardFilters.FEED_INCOMPLETE);
    }

    @Test
    void allHitsInStableOrder() {
        Facts f = with(a -> {
            a[0] = Set.of(900L);
            a[3] = List.of("Disney");
            a[5] = false;
            a[7] = Optional.of(1L);
            a[9] = 5000;
            a[11] = "";
            return a;
        });
        assertThat(codes(f))
                .containsExactly(
                        HardFilters.CATEGORY_RESTRICTED,
                        HardFilters.BRAND_IP,
                        HardFilters.MARGIN_BELOW_FLOOR,
                        HardFilters.STOCK_INSUFFICIENT,
                        HardFilters.PARCEL_OVERSIZE,
                        HardFilters.FEED_INCOMPLETE);
    }

    @Test
    void brandWordsAreWholeWordsCaseInsensitive() {
        List<String> words = List.of("Stanley", "LG", "Apple");
        assertThat(HardFilters.brandWordHits("STANLEY-style insulated tumbler", words))
                .containsExactly("Stanley");
        assertThat(HardFilters.brandWordHits("Pineapple slicer", words)).isEmpty();
        assertThat(HardFilters.brandWordHits("LG compatible remote", words))
                .as("words shorter than 3 characters are ignored")
                .isEmpty();
    }
}
