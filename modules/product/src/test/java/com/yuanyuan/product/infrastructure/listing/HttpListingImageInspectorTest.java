package com.yuanyuan.product.infrastructure.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 抓图检查与转存：SSRF / DNS rebinding 防护、重定向、大小与状态码、解码（含 WebP）、尺寸与白底、失败缓存、转存 key。 */
class HttpListingImageInspectorTest {

    /** 1×1 无损 WebP。 */
    static final byte[] WEBP = Base64.getDecoder().decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==");

    HttpServer server;
    final Map<String, byte[]> bodies = new ConcurrentHashMap<>();
    final Map<String, String> redirects = new ConcurrentHashMap<>();
    final AtomicInteger hits = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            hits.incrementAndGet();
            String path = ex.getRequestURI().getPath();
            if (redirects.containsKey(path)) {
                ex.getResponseHeaders().add("Location", redirects.get(path));
                ex.sendResponseHeaders(302, -1);
            } else if (bodies.containsKey(path)) {
                byte[] b = bodies.get(path);
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(b);
                }
            } else {
                ex.sendResponseHeaders(404, -1);
            }
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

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
        assertThat(ok.whiteCorners()).isEqualTo(4);
        assertThat(grey.whiteCorners()).isZero();
        assertThat(grey.whiteBackground()).isFalse();
    }

    @Test
    void productTouchingTheEdgeKeepsWhiteCorners() throws Exception {
        // 白底，键盘横向贴满左右两边（上下留白）：边缘白色比例不足，但四角是白的
        BufferedImage img = new BufferedImage(1600, 1000, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 1600, 1000);
        g.setColor(Color.DARK_GRAY);
        g.fillRect(0, 100, 1600, 800);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        ImageCheck edge = HttpListingImageInspector.analyze(out.toByteArray());
        assertThat(edge.whiteBorderPermille()).isLessThan(900);
        assertThat(edge.whiteCorners()).isEqualTo(4);
        assertThat(edge.whiteBackground()).isTrue();
    }

    @Test
    void decodesWebpAndRejectsOtherFormats() throws Exception {
        ImageCheck webp = HttpListingImageInspector.analyze(WEBP);
        assertThat(webp.fetched()).as(webp.reason()).isTrue();
        assertThat(webp.width()).isEqualTo(1);
        ByteArrayOutputStream bmp = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "bmp", bmp);
        assertThat(HttpListingImageInspector.analyze(bmp.toByteArray()).reason())
                .contains("unsupported");
        assertThat(HttpListingImageInspector.analyze("hello".getBytes()).fetched())
                .isFalse();
    }

    @Test
    void privateAddressesAreBlockedAtConnectTime() throws Exception {
        bodies.put("/a.png", png(1200, 1200, Color.WHITE, Color.BLACK));
        // 解析在建连时由固定的解析器完成：127.0.0.1 与解析到回环的域名都被拒，且请求根本没有发出
        SafeImageFetcher strict = new SafeImageFetcher(false);
        assertThat(strict.fetch(url("/a.png")).failure()).contains("private");
        assertThat(strict.fetch("http://localhost:" + server.getAddress().getPort() + "/a.png")
                        .failure())
                .contains("private");
        assertThat(hits.get()).isZero();
        assertThatThrownBy(() -> strict.resolveChecked("localhost"))
                .isInstanceOf(SafeImageFetcher.BlockedAddressException.class);
        assertThat(strict.resolveChecked("8.8.8.8")).hasSize(1);

        assertThat(strict.fetch("ftp://example.com/a.jpg").failure()).contains("http");
        assertThat(strict.fetch("http://user@example.com/a.jpg").failure()).contains("invalid");
        assertThat(strict.fetch("not a url").failure()).isNotNull();
        assertThat(strict.fetch("http://no-such-host.invalid/a.png").failure()).contains("resolved");

        assertThat(SafeImageFetcher.isPrivate(InetAddress.getByName("169.254.169.254")))
                .isTrue();
        assertThat(SafeImageFetcher.isPrivate(InetAddress.getByName("100.64.1.1")))
                .isTrue();
        assertThat(SafeImageFetcher.isPrivate(InetAddress.getByName("192.168.1.1")))
                .isTrue();
        assertThat(SafeImageFetcher.isPrivate(InetAddress.getByName("fd00::1"))).isTrue();
        assertThat(SafeImageFetcher.isPrivate(InetAddress.getByName("64:ff9b::a00:1")))
                .isTrue();
        assertThat(SafeImageFetcher.isPrivate(InetAddress.getByName("240.0.0.1")))
                .isTrue();
        assertThat(SafeImageFetcher.isPrivate(InetAddress.getByName("8.8.8.8"))).isFalse();
        assertThat(SafeImageFetcher.isPrivate(InetAddress.getByName("2001:4860:4860::8888")))
                .isFalse();
        assertThat(SafeImageFetcher.checkUri(URI.create("https://example.com/a.png")))
                .isNull();
    }

    @Test
    void fetchFollowsRedirectsAndCachesResults() throws Exception {
        SafeImageFetcher local = new SafeImageFetcher(true);
        HttpListingImageInspector inspector = new HttpListingImageInspector(local);
        bodies.put("/big.png", png(1200, 1000, Color.WHITE, Color.BLUE));
        redirects.put("/r1", "/r2");
        redirects.put("/r2", "/big.png");
        ImageCheck ok = inspector.inspectUrl(url("/r1"));
        assertThat(ok.fetched()).as(ok.reason()).isTrue();
        assertThat(ok.width()).isEqualTo(1200);
        int before = hits.get();
        assertThat(inspector.inspectUrl(url("/r1"))).isEqualTo(ok); // 成功结果缓存
        assertThat(hits.get()).isEqualTo(before);

        redirects.put("/loop", "/loop");
        assertThat(local.fetch(url("/loop")).failure()).contains("redirects");
        redirects.put("/ftp", "ftp://example.com/x");
        assertThat(local.fetch(url("/ftp")).failure()).contains("http");
        assertThat(inspector.inspectUrl(url("/missing")).reason()).isEqualTo("HTTP 404");
        assertThat(HttpListingImageInspector.FAILED_TTL).isLessThan(HttpListingImageInspector.OK_TTL);
        assertThat(HttpListingImageInspector.FAILED_TTL.toSeconds()).isEqualTo(60);
        assertThat(inspector.inspectUpload(1, "up_1").fetched()).isFalse();

        bodies.put("/huge", new byte[(int) SafeImageFetcher.MAX_BYTES + 1]);
        assertThat(local.fetch(url("/huge")).failure()).contains("15 MB");
    }

    @Test
    void rehostStoresByContentHash() throws Exception {
        byte[] img = png(1000, 1000, Color.WHITE, Color.RED);
        bodies.put("/k.png", img);
        bodies.put("/w.webp", WEBP);
        bodies.put("/t.txt", "plain".getBytes());
        ObjectStorage storage = mock(ObjectStorage.class);
        when(storage.publicUrl(anyString())).thenAnswer(i -> "https://cdn.example.test/" + i.getArgument(0));
        SafeImageFetcher fetcher = new SafeImageFetcher(true);
        HttpListingImageInspector inspector = new HttpListingImageInspector(fetcher);
        ObjectStorageListingImageStore store = new ObjectStorageListingImageStore(fetcher, storage, inspector);

        String stored = store.rehost(url("/k.png")).orElseThrow();
        assertThat(stored)
                .startsWith("https://cdn.example.test/product/listing/")
                .endsWith(".png");
        verify(storage).put(eq(stored.substring("https://cdn.example.test/".length())), eq("image/png"), any());
        assertThat(store.rehost(url("/k.png"))).contains(stored); // 同内容同 key
        assertThat(store.rehost(url("/w.webp")).orElseThrow()).endsWith(".webp");
        assertThat(store.rehost(url("/t.txt"))).isEmpty();
        assertThat(store.rehost(url("/missing"))).isEmpty();

        // 校验之后对方换了图（尺寸不同）：不转存
        bodies.put("/swap.png", png(1200, 1200, Color.WHITE, Color.RED));
        assertThat(inspector.inspectUrl(url("/swap.png")).width()).isEqualTo(1200);
        bodies.put("/swap.png", png(800, 800, Color.WHITE, Color.RED));
        assertThat(store.rehost(url("/swap.png"))).isEmpty();

        doThrow(new IllegalStateException("down")).when(storage).put(anyString(), anyString(), any());
        assertThat(store.rehost(url("/k.png"))).isEmpty();

        assertThat(ObjectStorageListingImageStore.sniff(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0})[1])
                .isEqualTo("image/jpeg");
        assertThat(ObjectStorageListingImageStore.sniff("GIF89a....".getBytes())[0])
                .isEqualTo("gif");
        assertThat(ObjectStorageListingImageStore.sniff(new byte[] {1})).isNull();
    }

    /** 上传图片（变更 iteration-4 #384）：按卖家解析 key、读回检查、非图片与他人 uploadId 失败、转存与校验后被覆盖不转存。 */
    @Test
    void uploadedImagesAreInspectedPerSellerAndRehosted() throws Exception {
        String id = "upl_" + "a".repeat(32);
        String key = com.yuanyuan.product.application.listing.ListingUploads.key(7, id);
        assertThat(key).isEqualTo("listing-upload/7/" + id);
        assertThat(com.yuanyuan.product.application.listing.ListingUploads.key(7, "up_1"))
                .isNull();
        java.util.Map<String, byte[]> objects = new java.util.concurrent.ConcurrentHashMap<>();
        objects.put(key, png(1200, 1200, Color.WHITE, Color.RED));
        objects.put("listing-upload/7/upl_" + "b".repeat(32), "plain".getBytes());
        ObjectStorage storage = mock(ObjectStorage.class);
        when(storage.get(anyString(), org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(i -> java.util.Optional.ofNullable(objects.get((String) i.getArgument(0))));
        when(storage.publicUrl(anyString())).thenAnswer(i -> "https://cdn.example.test/" + i.getArgument(0));
        SafeImageFetcher fetcher = new SafeImageFetcher(true);
        HttpListingImageInspector inspector = new HttpListingImageInspector(fetcher, storage);
        ObjectStorageListingImageStore store = new ObjectStorageListingImageStore(fetcher, storage, inspector);

        ImageCheck ok = inspector.inspectUpload(7, id);
        assertThat(ok.fetched()).as(ok.reason()).isTrue();
        assertThat(ok.width()).isEqualTo(1200);
        assertThat(inspector.inspectUpload(8, id).fetched()).isFalse(); // 别的卖家
        assertThat(inspector.inspectUpload(7, "upl_" + "b".repeat(32)).reason()).contains("not a JPEG");
        assertThat(inspector.inspectUpload(7, "upl_" + "c".repeat(32)).reason()).contains("was not found");
        assertThat(inspector.inspectUpload(7, "../etc/passwd").fetched()).isFalse();

        String stored = store.rehostUpload(7, id).orElseThrow();
        assertThat(stored)
                .startsWith("https://cdn.example.test/product/listing/")
                .endsWith(".png");
        verify(storage).put(eq(stored.substring("https://cdn.example.test/".length())), eq("image/png"), any());
        assertThat(store.rehostUpload(8, id)).isEmpty();
        // 校验后被覆盖成另一张图：不转存
        objects.put(key, png(900, 900, Color.WHITE, Color.RED));
        assertThat(store.rehostUpload(7, id)).isEmpty();
    }
}
