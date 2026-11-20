package com.yuanyuan.product.infrastructure.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.ImageIngestApi;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * {@link ImageIngestApi} 的实现（平台 SPI 计划 G1b，platform-spi #730）：复用发品协议的 {@link SafeImageFetcher}（SSRF 与 DNS rebinding
 * 防护、15 MB、超时、逐跳复查重定向，均不放松），按文件头识别格式、解码取宽高（{@link HttpListingImageInspector#analyze}，像素上限同发品），
 * 写入 {@code keyPrefix + sha256 + 扩展名}。日志只记对象 key 与异常类名，不打印地址。
 */
@Service
class SafeImageIngestService implements ImageIngestApi {

    private static final Logger log = LoggerFactory.getLogger(SafeImageIngestService.class);
    private static final Pattern PREFIX = Pattern.compile("^[a-z0-9][a-z0-9_/-]{0,62}/$");

    private final SafeImageFetcher fetcher;
    private final ObjectStorage storage;

    SafeImageIngestService(SafeImageFetcher fetcher, ObjectStorage storage) {
        this.fetcher = fetcher;
        this.storage = storage;
    }

    @Override
    public IngestResult ingest(String url, String keyPrefix) {
        checkPrefix(keyPrefix);
        if (url == null || url.isBlank()) {
            return IngestResult.rejected(Failure.INVALID_URL, "the URL is empty");
        }
        SafeImageFetcher.Fetched f = fetcher.fetch(url);
        if (!f.ok()) {
            Failure code = classify(f.failure());
            return f.retryable() ? IngestResult.failed(code, f.failure()) : IngestResult.rejected(code, f.failure());
        }
        byte[] bytes = f.bytes();
        String[] type = ObjectStorageListingImageStore.sniff(bytes);
        if (type == null) {
            return IngestResult.rejected(Failure.NOT_AN_IMAGE, "the file is not a JPEG, PNG, GIF or WebP image");
        }
        ImageCheck check = HttpListingImageInspector.analyze(bytes);
        if (!check.fetched()) {
            return IngestResult.rejected(Failure.NOT_AN_IMAGE, check.reason());
        }
        String sha = Hashes.sha256Hex(bytes);
        String key = keyPrefix + sha + "." + type[0];
        try {
            storage.put(key, type[1], bytes);
        } catch (RuntimeException e) {
            log.warn(
                    "image ingest store failed key={} error={}",
                    key,
                    e.getClass().getSimpleName());
            return IngestResult.failed(Failure.STORAGE_ERROR, "the image can't be stored");
        }
        return IngestResult.stored(
                key, storage.publicUrl(key), check.width(), check.height(), sha, type[1], bytes.length);
    }

    /** 前缀格式合法、不含 {@code ..}、落在公开前缀内。 */
    static void checkPrefix(String keyPrefix) {
        boolean ok = keyPrefix != null
                && PREFIX.matcher(keyPrefix).matches()
                && !keyPrefix.contains("..")
                && !keyPrefix.contains("//")
                && ObjectStorage.PUBLIC_PREFIXES.stream().anyMatch(keyPrefix::startsWith);
        if (!ok) {
            throw new BizException(ProductError.PRODUCT_IMAGE_INGEST_INVALID);
        }
    }

    /** 把抓取器的英文原因映射为原因码（同包内的抓取器文案，单测固定）。 */
    static Failure classify(String failure) {
        String f = failure == null ? "" : failure;
        if (f.contains("private or reserved")) {
            return Failure.BLOCKED_ADDRESS;
        }
        if (f.contains("only http") || f.contains("host is invalid") || f.contains("malformed")) {
            return Failure.INVALID_URL;
        }
        if (f.contains("15 MB")) {
            return Failure.TOO_LARGE;
        }
        if (f.startsWith("HTTP ")) {
            return Failure.HTTP_ERROR;
        }
        return Failure.FETCH_ERROR;
    }
}
