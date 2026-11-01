package com.yuanyuan.product.infrastructure.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.URI;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** 抓图检查：SSRF 防护、解码、尺寸与主图白底。 */
class HttpListingImageInspectorTest {

    final HttpListingImageInspector inspector = new HttpListingImageInspector(false);

    static byte[] png(int w, int h, Color background, Color center) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(background);
        g.fillRect(0, 0, w, h);
        g.setColor(center);
        g.fillRect(w / 4, h / 4, w / 2, h / 2);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void whiteBackgroundAndSize() throws Exception {
        ImageCheck ok = HttpListingImageInspector.analyze(png(1200, 900, Color.WHITE, Color.BLACK));
        assertThat(ok.fetched()).isTrue();
        assertThat(ok.width()).isEqualTo(1200);
        assertThat(ok.height()).isEqualTo(900);
        assertThat(ok.whiteBorderPermille()).isGreaterThanOrEqualTo(990);

        ImageCheck grey = HttpListingImageInspector.analyze(png(2400, 2400, Color.GRAY, Color.BLACK));
        assertThat(grey.width()).isEqualTo(2400); // 缩样读取，仍报告原始尺寸
        assertThat(grey.whiteBorderPermille()).isZero();
    }

    @Test
    void notAnImage() {
        assertThat(HttpListingImageInspector.analyze("hello".getBytes()).fetched())
                .isFalse();
    }

    @Test
    void ssrfGuard() throws Exception {
        assertThat(inspector.checkTarget(URI.create("ftp://example.com/a.jpg"))).contains("http");
        assertThat(inspector.checkTarget(URI.create("http://127.0.0.1/a.jpg"))).contains("private");
        assertThat(inspector.checkTarget(URI.create("http://user@example.com/a.jpg")))
                .contains("invalid");
        assertThat(inspector.inspectUrl("http://10.0.0.8/x.png").fetched()).isFalse();
        assertThat(inspector.inspectUrl("not a url").fetched()).isFalse();
        assertThat(HttpListingImageInspector.isPrivate(InetAddress.getByName("169.254.169.254")))
                .isTrue();
        assertThat(HttpListingImageInspector.isPrivate(InetAddress.getByName("100.64.1.1")))
                .isTrue();
        assertThat(HttpListingImageInspector.isPrivate(InetAddress.getByName("192.168.1.1")))
                .isTrue();
        assertThat(HttpListingImageInspector.isPrivate(InetAddress.getByName("fd00::1")))
                .isTrue();
        assertThat(HttpListingImageInspector.isPrivate(InetAddress.getByName("8.8.8.8")))
                .isFalse();
        assertThat(new HttpListingImageInspector(true).checkTarget(URI.create("http://127.0.0.1/a.jpg")))
                .isNull();
        assertThat(inspector.inspectUpload(1, "up_1").fetched()).isFalse();
    }
}
