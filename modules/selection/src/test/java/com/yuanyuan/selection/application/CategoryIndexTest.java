package com.yuanyuan.selection.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import com.yuanyuan.product.api.RestrictedType;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 类目索引：发给 AI 的清单只用序号（雪花 id 会被个人信息守卫当成卡号，platform-spi #634）、继承受限类型与合规标记、停用的不进。 */
class CategoryIndexTest {

    static CategoryNode node(
            long id,
            String name,
            boolean leaf,
            String status,
            RestrictedType r,
            List<String> flags,
            List<CategoryNode> children) {
        return new CategoryNode(
                id, 0, 1, "/" + id + "/", name, leaf, 0, status, null, null, null, flags, null, r, children);
    }

    static final long KITCHEN = 2123329165417037826L;
    static final long FOOD = 2123329165417037901L;
    static final long OFF = 2123329165417037999L;

    CategoryIndex index() {
        return new CategoryIndex(List.of(node(
                2123329165417037000L,
                "Home",
                false,
                "ENABLED",
                null,
                List.of("PROP65"),
                List.of(
                        node(KITCHEN, "Kitchen", true, "ENABLED", null, List.of(), List.of()),
                        node(FOOD, "Snacks", true, "ENABLED", RestrictedType.FOOD, List.of(), List.of()),
                        node(OFF, "Old", true, "DISABLED", null, List.of(), List.of())))));
    }

    @Test
    void promptListUsesSequenceNumbersNotSnowflakeIds() {
        CategoryIndex idx = index();
        assertThat(idx.promptList()).isEqualTo("1|Home > Kitchen\n2|Home > Snacks");
        assertThat(idx.promptList()).doesNotContainPattern("\\d{6,}");
        assertThat(idx.bySeq(1)).hasValueSatisfying(i -> assertThat(i.id()).isEqualTo(KITCHEN));
        assertThat(idx.bySeq(2)).hasValueSatisfying(i -> assertThat(i.id()).isEqualTo(FOOD));
        assertThat(idx.bySeq(0)).isEmpty();
        assertThat(idx.bySeq(3)).as("disabled leaves are not listed").isEmpty();
    }

    @Test
    void restrictionsAndFlagsAreInherited() {
        CategoryIndex idx = index();
        assertThat(idx.leaf(FOOD)).hasValueSatisfying(i -> {
            assertThat(i.restrictedType()).isEqualTo("FOOD");
            assertThat(i.flags()).contains("PROP65");
        });
        assertThat(idx.leaf(OFF)).isEmpty();
        assertThat(idx.within(KITCHEN, java.util.Set.of(2123329165417037000L))).isTrue();
    }
}
