package com.yuanyuan.product.infrastructure.listing;

import com.yuanyuan.product.application.listing.ListingImageInspector;
import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 按 URL 抓图检查（设计“公网访问与发布 / 安全”）：只允许 http/https；解析后的地址禁止内网、回环、链路本地与保留地址（防 SSRF），
 * 跟随重定向时逐跳复查；限制大小（15 MB）与超时；只解码 JPEG / PNG / GIF / BMP；按缩样计算尺寸与主图白底比例。结果缓存 10 分钟。
 *
 * <p>一期只做检查，不转存；转存到平台存储随预签名上传（uploadImage）一起上线。
 */
@Component
class HttpListingImageInspector implements ListingImageInspector {

    private static final Logger log = LoggerFactory.getLogger(HttpListingImageInspector.class);
    static final long MAX_BYTES = 15L * 1024 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private static final Duration CACHE_TTL = Duration.ofMinutes(10);

    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final boolean allowPrivate;
    private final Map<String, Cached> cache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
            return size() > 2000;
        }
    };

    private record Cached(ImageCheck check, Instant at) {}

    HttpListingImageInspector(@Value("${shop.listing.images.allow-private-hosts:false}") boolean allowPrivate) {
        this.allowPrivate = allowPrivate;
    }

    @Override
    public ImageCheck inspectUpload(long sellerId, String uploadId) {
        return ImageCheck.failed(
                "uploadId " + uploadId + " was not found (image uploads are not available yet; use a public URL)");
    }

    @Override
    public ImageCheck inspectUrl(String url) {
        synchronized (cache) {
            Cached c = cache.get(url);
            if (c != null && c.at().plus(CACHE_TTL).isAfter(Instant.now())) {
                return c.check();
            }
        }
        ImageCheck check = fetchAndAnalyze(url);
        synchronized (cache) {
            cache.put(url, new Cached(check, Instant.now()));
        }
        return check;
    }

    private ImageCheck fetchAndAnalyze(String url) {
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            return ImageCheck.failed("the URL is malformed");
        }
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            String blocked = checkTarget(uri);
            if (blocked != null) {
                return ImageCheck.failed(blocked);
            }
            try {
                HttpResponse<InputStream> resp = http.send(
                        HttpRequest.newBuilder(uri)
                                .timeout(Duration.ofSeconds(10))
                                .header("User-Agent", "YuanyuanListingBot/1.0")
                                .header("Accept", "image/jpeg,image/png,image/gif,image/*;q=0.8")
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                int status = resp.statusCode();
                if (status >= 300 && status < 400) {
                    resp.body().close();
                    String location = resp.headers().firstValue("Location").orElse(null);
                    if (location == null) {
                        return ImageCheck.failed("redirect without Location");
                    }
                    uri = uri.resolve(location);
                    continue;
                }
                if (status != 200) {
                    resp.body().close();
                    return ImageCheck.failed("HTTP " + status);
                }
                long declared =
                        resp.headers().firstValueAsLong("Content-Length").orElse(-1);
                if (declared > MAX_BYTES) {
                    resp.body().close();
                    return ImageCheck.failed("the image is larger than 15 MB");
                }
                byte[] bytes;
                try (InputStream in = resp.body()) {
                    bytes = in.readNBytes((int) MAX_BYTES + 1);
                }
                if (bytes.length > MAX_BYTES) {
                    return ImageCheck.failed("the image is larger than 15 MB");
                }
                return analyze(bytes);
            } catch (IOException e) {
                log.info(
                        "listing image fetch failed host={} error={}",
                        uri.getHost(),
                        e.getClass().getSimpleName());
                return ImageCheck.failed("the image can't be downloaded");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ImageCheck.failed("the download was interrupted");
            }
        }
        return ImageCheck.failed("too many redirects");
    }

    /** 返回拒绝原因；允许时返回 null。 */
    String checkTarget(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return "only http and https URLs are allowed";
        }
        if (uri.getHost() == null || uri.getUserInfo() != null) {
            return "the URL host is invalid";
        }
        if (allowPrivate) {
            return null;
        }
        try {
            for (InetAddress a : InetAddress.getAllByName(uri.getHost())) {
                if (isPrivate(a)) {
                    return "the URL points to a private or reserved address";
                }
            }
        } catch (UnknownHostException e) {
            return "the host can't be resolved";
        }
        return null;
    }

    static boolean isPrivate(InetAddress a) {
        if (a.isAnyLocalAddress()
                || a.isLoopbackAddress()
                || a.isLinkLocalAddress()
                || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet6Address) {
            return (b[0] & 0xFE) == 0xFC; // fc00::/7 唯一本地地址
        }
        int first = b[0] & 0xFF;
        int second = b[1] & 0xFF;
        return first == 0 // 0.0.0.0/8
                || (first == 100 && second >= 64 && second <= 127) // 100.64.0.0/10 运营商 NAT
                || (first == 192 && second == 0 && (b[2] & 0xFF) == 0) // 192.0.0.0/24
                || (first == 198 && (second == 18 || second == 19)) // 基准测试
                || first >= 240; // 保留与广播
    }

    /** 解码并计算尺寸与边缘白色比例（大图按缩样读取，最长边约 1000 像素）。 */
    static ImageCheck analyze(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (in == null) {
                return ImageCheck.failed("the file is not an image");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return ImageCheck.failed("unsupported image format (use JPEG or PNG)");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if ((long) w * h > 100_000_000L) {
                    return ImageCheck.failed("the image has too many pixels");
                }
                ImageReadParam param = reader.getDefaultReadParam();
                int step = Math.max(1, Math.max(w, h) / 1000);
                param.setSourceSubsampling(step, step, 0, 0);
                BufferedImage img = reader.read(0, param);
                return ImageCheck.ok(w, h, whiteBorderRatio(img));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return ImageCheck.failed("the image can't be decoded");
        }
    }

    /** 外圈（各边 3%）像素中 RGB 都 ≥ 245 且不透明（或完全透明按白处理）的比例。 */
    static double whiteBorderRatio(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int bw = Math.max(1, w * 3 / 100);
        int bh = Math.max(1, h * 3 / 100);
        long total = 0;
        long white = 0;
        for (int y = 0; y < h; y++) {
            boolean edgeRow = y < bh || y >= h - bh;
            for (int x = 0; x < w; x++) {
                if (!edgeRow && x >= bw && x < w - bw) {
                    continue;
                }
                int argb = img.getRGB(x, y);
                int alpha = (argb >>> 24) & 0xFF;
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                int bl = argb & 0xFF;
                total++;
                if (alpha < 16 || (r >= 245 && g >= 245 && bl >= 245)) {
                    white++;
                }
            }
        }
        return total == 0 ? 0 : (double) white / total;
    }
}
