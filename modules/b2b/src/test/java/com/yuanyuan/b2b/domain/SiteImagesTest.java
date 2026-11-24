package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** 图片按内容识别真实类型，只收站点契约允许的 webp / jpg / png。 */
class SiteImagesTest {

    @Test
    void sniffsRealType() {
        assertThat(SiteImages.sniff(bytes(0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 0)))
                .hasValueSatisfying(t -> {
                    assertThat(t.ext()).isEqualTo("png");
                    assertThat(t.contentType()).isEqualTo("image/png");
                });
        assertThat(SiteImages.sniff(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 0, 0, 0, 0, 0, 0, 0)))
                .hasValueSatisfying(t -> assertThat(t.ext()).isEqualTo("jpg"));
        assertThat(SiteImages.sniff("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1)))
                .hasValueSatisfying(t -> assertThat(t.ext()).isEqualTo("webp"));
    }

    @Test
    void rejectsEverythingElse() {
        assertThat(SiteImages.sniff("GIF89a......".getBytes(StandardCharsets.ISO_8859_1)))
                .isEmpty();
        assertThat(SiteImages.sniff("<svg xmlns=\"x\"/>".getBytes(StandardCharsets.UTF_8)))
                .isEmpty();
        assertThat(SiteImages.sniff("RIFF\0\0\0\0WAVEfmt ".getBytes(StandardCharsets.ISO_8859_1)))
                .isEmpty();
        assertThat(SiteImages.sniff(new byte[0])).isEmpty();
        assertThat(SiteImages.sniff(null)).isEmpty();
    }

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) {
            b[i] = (byte) v[i];
        }
        return b;
    }
}
