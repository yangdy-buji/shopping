package com.yuanyuan.product.infrastructure.listing;

import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.application.listing.ListingImageInspector;
import com.yuanyuan.product.application.listing.ListingUploads;
import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 按 URL 抓图检查（设计“公网访问与发布 / 安全”）：抓取由 {@link SafeImageFetcher} 完成（SSRF 与 DNS rebinding 防护、15 MB、超时、
 * 逐跳复查重定向）；解码 JPEG / PNG / GIF / WebP（WebP 由 TwelveMonkeys ImageIO 插件提供）；按缩样计算尺寸与主图白底比例。
 * 结果缓存：成功 10 分钟；失败 60 秒（对方修好图片后能较快重试通过）。
 */
@Component
class HttpListingImageInspector implements ListingImageInspector {

    static final Duration OK_TTL = Duration.ofMinutes(10);
    static final Duration FAILED_TTL = Duration.ofSeconds(60);
    /** 接受的格式（ImageIO 读取器的格式名）。 */
    static final java.util.Set<String> FORMATS = java.util.Set.of("jpeg", "jpg", "png", "gif", "webp");

    static {
        // fat jar 下 ServiceLoader 的插件发现依赖类加载器；显式扫描一次，确保 WebP 读取器已注册
        ImageIO.scanForPlugins();
    }

    private final SafeImageFetcher fetcher;
    /** 读回上传图片；单测按 URL 检查时可为空。 */
    private final ObjectStorage storage;

    private final Map<String, Cached> cache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
            return size() > 2000;
        }
    };

    private record Cached(ImageCheck check, Instant expiresAt) {}

    HttpListingImageInspector(SafeImageFetcher fetcher) {
        this(fetcher, null);
    }

    @Autowired
    HttpListingImageInspector(SafeImageFetcher fetcher, ObjectStorage storage) {
        this.fetcher = fetcher;
        this.storage = storage;
    }

    /**
     * 上传图片（变更 iteration-4 #384）：uploadId 按卖家解析到私有 key（别的卖家的 uploadId 解析不到），服务端读回对象，
     * 按文件头确认是 JPEG / PNG / GIF / WebP，再与 URL 图片同一套解码检查；结果按 key 缓存（成功 10 分钟、失败 60 秒）。
     */
    @Override
    public ImageCheck inspectUpload(long sellerId, String uploadId) {
        String key = ListingUploads.key(sellerId, uploadId);
        if (key == null || storage == null) {
            return ImageCheck.failed("uploadId " + uploadId + " was not found; request an upload URL first");
        }
        String cacheKey = "upload:" + key;
        Instant now = Instant.now();
        synchronized (cache) {
            Cached c = cache.get(cacheKey);
            if (c != null && c.expiresAt().isAfter(now)) {
                return c.check();
            }
        }
        ImageCheck check = analyzeUpload(uploadBytes(sellerId, uploadId), uploadId);
        synchronized (cache) {
            cache.put(cacheKey, new Cached(check, now.plus(check.fetched() ? OK_TTL : FAILED_TTL)));
        }
        return check;
    }

    /** 读回上传对象；格式不合法、不存在或超过 10 MB 返回 null。 */
    byte[] uploadBytes(long sellerId, String uploadId) {
        String key = ListingUploads.key(sellerId, uploadId);
        if (key == null || storage == null) {
            return null;
        }
        try {
            return storage.get(key, ListingUploads.MAX_BYTES).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static ImageCheck analyzeUpload(byte[] bytes, String uploadId) {
        if (bytes == null) {
            return ImageCheck.failed("uploadId " + uploadId
                    + " was not found (upload the file with the URL from POST /open/listing/v1/uploads, max 10 MB)");
        }
        if (ObjectStorageListingImageStore.sniff(bytes) == null) {
            return ImageCheck.failed("the uploaded file is not a JPEG, PNG, GIF or WebP image");
        }
        return analyze(bytes);
    }

    @Override
    public ImageCheck inspectUrl(String url) {
        Instant now = Instant.now();
        synchronized (cache) {
            Cached c = cache.get(url);
            if (c != null && c.expiresAt().isAfter(now)) {
                return c.check();
            }
        }
        SafeImageFetcher.Fetched f = fetcher.fetch(url);
        ImageCheck check = f.ok() ? analyze(f.bytes()) : ImageCheck.failed(f.failure());
        synchronized (cache) {
            cache.put(url, new Cached(check, now.plus(check.fetched() ? OK_TTL : FAILED_TTL)));
        }
        return check;
    }

    /** 解码并计算尺寸与边缘白色比例（大图按缩样读取，最长边约 1000 像素）。 */
    static ImageCheck analyze(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (in == null) {
                return ImageCheck.failed("the file is not an image");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return ImageCheck.failed("unsupported image format (use JPEG, PNG, GIF or WebP)");
            }
            ImageReader reader = readers.next();
            try {
                if (!FORMATS.contains(reader.getFormatName().toLowerCase(java.util.Locale.ROOT))) {
                    return ImageCheck.failed("unsupported image format (use JPEG, PNG, GIF or WebP)");
                }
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
                return ImageCheck.ok(w, h, whiteBorderRatio(img), whiteCorners(img));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return ImageCheck.failed("the image can't be decoded");
        }
    }

    /** 四个角（各 3% × 3%）中至少 90% 像素接近纯白的角数：用来区分“背景不白”与“主体贴边”。 */
    static int whiteCorners(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int bw = Math.max(1, w * 3 / 100);
        int bh = Math.max(1, h * 3 / 100);
        int corners = 0;
        int[][] origins = {{0, 0}, {w - bw, 0}, {0, h - bh}, {w - bw, h - bh}};
        for (int[] o : origins) {
            long total = 0;
            long white = 0;
            for (int y = o[1]; y < o[1] + bh; y++) {
                for (int x = o[0]; x < o[0] + bw; x++) {
                    total++;
                    if (nearWhite(img.getRGB(x, y))) {
                        white++;
                    }
                }
            }
            if (white * 10 >= total * 9) {
                corners++;
            }
        }
        return corners;
    }

    private static boolean nearWhite(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int bl = argb & 0xFF;
        return alpha < 16 || (r >= 245 && g >= 245 && bl >= 245);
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
                total++;
                if (nearWhite(img.getRGB(x, y))) {
                    white++;
                }
            }
        }
        return total == 0 ? 0 : (double) white / total;
    }
}
