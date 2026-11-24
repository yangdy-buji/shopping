package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * B2B 步 1 T8 步骤 0：B2B 商品文案（官网 24 个商品）是正常的商品描述，不应被 {@code PiiGuard} STRICT 拦下，所以翻译草稿不需要放宽个人信息守卫
 * （b2b-#10）。样例是真实文案里最接近“数量 + 单位 / 尺寸 / 包装”的几条；完整核对用环境变量 {@code B2B_CATALOG_JSON} 指向站点仓库的
 * PRODUCT_CATALOG.json（只读，不入库）。
 */
class PiiGuardCatalogTextTest {

    private static final List<String> SAMPLE = List.of(
            "Hard enamel lapel pins in fun shapes with glossy pastel colors and gold outlines — popular for brand merch, school events and collectible sets.",
            "Shape, colors, plating, backing and packaging",
            "Iron / zinc alloy, hard enamel",
            "25–50 mm per design",
            "Butterfly clutch; safety pin option",
            "Opp bag, gift card or blister",
            "硬珐琅胸针，亮面马卡龙色与金色描边，适合品牌周边、校园活动和收藏套装。",
            "按图案 25–50 毫米",
            "OPP 袋、吊卡或吸塑卡");

    @Test
    void representativeProductTextPassesStrictGuard() {
        for (String t : SAMPLE) {
            assertThat(PiiGuard.check(Map.of("source", t))).as(t).isEmpty();
        }
        assertThat(PiiGuard.check(Map.of("source", String.join("\n", SAMPLE)))).isEmpty();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "B2B_CATALOG_JSON", matches = ".+")
    void allRealProductsPassStrictGuard() throws Exception {
        JsonNode root = new JsonMapper().readTree(Files.readString(Path.of(System.getenv("B2B_CATALOG_JSON"))));
        JsonNode products = root.get("products");
        assertThat(products.size()).isEqualTo(24);
        List<String> hits = new ArrayList<>();
        for (JsonNode p : products) {
            StringBuilder all = new StringBuilder();
            p.properties().forEach(e -> collect(e.getValue(), all));
            if (PiiGuard.check(Map.of("source", all.toString())).isPresent()) {
                hits.add(p.get("id").asString());
            }
        }
        assertThat(hits).isEmpty();
    }

    private static void collect(JsonNode n, StringBuilder out) {
        if (n.isString()) {
            out.append(n.asString()).append('\n');
        } else if (n.isArray()) {
            n.forEach(x -> collect(x, out));
        }
    }
}
