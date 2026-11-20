package com.yuanyuan.product.infrastructure.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.ImageIngestApi.Failure;
import com.yuanyuan.product.api.ImageIngestApi.IngestResult;
import com.yuanyuan.product.api.ImageIngestApi.Outcome;
import com.yuanyuan.product.api.ProductError;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 按地址转存（G1b，platform-spi #730、#731）：成功的 key 与元数据、前缀校验、可重试与不可重试的分类、内网地址被拒。 */
class SafeImageIngestServiceTest {

    HttpServer server;
    final Map<String, byte[]> bodies = new ConcurrentHashMap<>();
    final Map<String, Integer> statuses = new ConcurrentHashMap<>();
    ObjectStorage storage;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            if (statuses.containsKey(path)) {
                ex.sendResponseHeaders(statuses.get(path), -1);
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
        storage = mock(ObjectStorage.class);
        when(storage.publicUrl(anyString())).thenAnswer(i -> "https://static.example.test/" + i.getArgument(0));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    static byte[] png(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(Color.ORANGE);
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void storesUnderPrefixByContentHash() throws Exception {
        byte[] img = png(640, 480);
        bodies.put("/a.png", img);
        SafeImageIngestService svc = new SafeImageIngestService(new SafeImageFetcher(true), storage);

        IngestResult r = svc.ingest(url("/a.png"), "assets/");

        assertThat(r.ok()).isTrue();
        String sha = Hashes.sha256Hex(img);
        assertThat(r.objectKey()).isEqualTo("assets/" + sha + ".png");
        assertThat(r.publicUrl()).isEqualTo("https://static.example.test/assets/" + sha + ".png");
        assertThat(r.width()).isEqualTo(640);
        assertThat(r.height()).isEqualTo(480);
        assertThat(r.sha256()).isEqualTo(sha);
        assertThat(r.contentType()).isEqualTo("image/png");
        assertThat(r.sizeBytes()).isEqualTo(img.length);
        verify(storage).put(eq("assets/" + sha + ".png"), eq("image/png"), any());
    }

    @Test
    void prefixMustBePublicAndWellFormed() {
        SafeImageIngestService svc = new SafeImageIngestService(new SafeImageFetcher(true), storage);
        for (String bad :
                new String[] {null, "", "assets", "aftersale/", "assets/../aftersale/", "Assets/", "/assets/"}) {
            assertThatThrownBy(() -> svc.ingest(url("/a.png"), bad))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo(ProductError.PRODUCT_IMAGE_INGEST_INVALID.code());
        }
        SafeImageIngestService.checkPrefix("assets/");
        SafeImageIngestService.checkPrefix("product/ingest/");
    }

    @Test
    void classifiesFailures() throws Exception {
        statuses.put("/down", 503);
        statuses.put("/busy", 429);
        statuses.put("/gone", 404);
        bodies.put("/t.txt", "plain".getBytes());
        SafeImageIngestService svc = new SafeImageIngestService(new SafeImageFetcher(true), storage);

        assertThat(svc.ingest(url("/down"), "assets/"))
                .extracting(IngestResult::outcome, IngestResult::failure)
                .containsExactly(Outcome.FAILED, Failure.HTTP_ERROR);
        assertThat(svc.ingest(url("/busy"), "assets/").outcome()).isEqualTo(Outcome.FAILED);
        assertThat(svc.ingest(url("/gone"), "assets/"))
                .extracting(IngestResult::outcome, IngestResult::failure)
                .containsExactly(Outcome.REJECTED, Failure.HTTP_ERROR);
        assertThat(svc.ingest(url("/t.txt"), "assets/"))
                .extracting(IngestResult::outcome, IngestResult::failure)
                .containsExactly(Outcome.REJECTED, Failure.NOT_AN_IMAGE);
        assertThat(svc.ingest("ftp://example.com/a.png", "assets/"))
                .extracting(IngestResult::outcome, IngestResult::failure)
                .containsExactly(Outcome.REJECTED, Failure.INVALID_URL);
        // 连接被拒（端口未监听）：临时故障
        assertThat(svc.ingest("http://127.0.0.1:1/a.png", "assets/").outcome()).isEqualTo(Outcome.FAILED);
        verify(storage, never()).put(anyString(), anyString(), any());

        bodies.put("/a.png", png(10, 10));
        doThrow(new IllegalStateException("down")).when(storage).put(anyString(), anyString(), any());
        assertThat(svc.ingest(url("/a.png"), "assets/"))
                .extracting(IngestResult::outcome, IngestResult::failure)
                .containsExactly(Outcome.FAILED, Failure.STORAGE_ERROR);
    }

    @Test
    void privateAddressesAreRejectedWithoutRetry() throws Exception {
        bodies.put("/a.png", png(10, 10));
        SafeImageIngestService strict = new SafeImageIngestService(new SafeImageFetcher(false), storage);
        for (String u : new String[] {
            url("/a.png"),
            "http://localhost:" + server.getAddress().getPort() + "/a.png",
            "http://10.0.0.8/a.png",
            "http://169.254.169.254/latest/meta-data/"
        }) {
            assertThat(strict.ingest(u, "assets/"))
                    .as(u)
                    .extracting(IngestResult::outcome, IngestResult::failure)
                    .containsExactly(Outcome.REJECTED, Failure.BLOCKED_ADDRESS);
        }
        verify(storage, never()).put(anyString(), anyString(), any());
    }
}
