package com.yuanyuan.growth.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 与买家站 {@code src/lib/post-template.test.ts} 用同一组测试向量：两边算出的签名必须相同。 */
class RenderSignatureTest {

    @Test
    void sharedTestVector() {
        String c = RenderSignature.canonical(
                "price-badge", "4:5", "Cozy\nMug", "$19.99", 1893456000L, List.of("https://img.example.com/a.jpg"));
        assertThat(c).isEqualTo("price-badge\n4:5\nCozy Mug\n$19.99\n1893456000\nhttps://img.example.com/a.jpg");
        assertThat(RenderSignature.sign("test-render-key", c))
                .isEqualTo("850538f34e9d7fe6a0186c54aa9d76184855fd73b9c4cca4097aeabd37e78b92");
    }

    @Test
    void sizes() {
        assertThat(RenderSignature.size("1:1")).containsExactly(1080, 1080);
        assertThat(RenderSignature.size("4:5")).containsExactly(1080, 1350);
        assertThat(RenderSignature.size("2:3")).containsExactly(1000, 1500);
        assertThat(RenderSignature.size("9:16")).containsExactly(1080, 1920);
    }
}
