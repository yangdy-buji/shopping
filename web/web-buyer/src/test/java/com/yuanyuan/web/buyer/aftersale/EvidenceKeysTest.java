package com.yuanyuan.web.buyer.aftersale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 售后凭证文件键只接受为当前买家签发的格式（迭代 4 安全自查 S-03）。 */
class EvidenceKeysTest {

    static final String OWN = "aftersale/2026/12/42-0f8fad5b-d9cb-469f-a165-70867728950e.jpg";

    @Test
    void acceptsOwnKeysAndEmpty() {
        assertThat(AftersaleController.evidenceKeys(List.of(OWN), 42L)).containsExactly(OWN);
        assertThat(AftersaleController.evidenceKeys(null, 42L)).isNull();
        assertThat(AftersaleController.evidenceKeys(List.of(), 42L)).isEmpty();
    }

    @Test
    void rejectsForeignTraversalAndArbitraryKeys() {
        for (String k : new String[] {
            "aftersale/2026/12/43-0f8fad5b-d9cb-469f-a165-70867728950e.jpg", // 他人的凭证
            "aftersale/2026/12/421-0f8fad5b-d9cb-469f-a165-70867728950e.jpg", // 买家 id 前缀碰撞
            "product/2026/12/1.jpg",
            "aftersale/2026/12/42-0f8fad5b-d9cb-469f-a165-70867728950e.jpg/../../product/x.jpg",
            "https://evil.example/x.jpg",
            "aftersale/2026/12/42-0f8fad5b-d9cb-469f-a165-70867728950e.svg",
            ""
        }) {
            assertThatThrownBy(() -> AftersaleController.evidenceKeys(List.of(k), 42L))
                    .as(k)
                    .isInstanceOf(BizException.class);
        }
        assertThatThrownBy(() -> AftersaleController.evidenceKeys(Collections.nCopies(10, OWN), 42L))
                .isInstanceOf(BizException.class);
    }
}
