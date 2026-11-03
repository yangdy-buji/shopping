package com.yuanyuan.product.infrastructure.listing;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.application.listing.ListingImageStore;
import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;
import java.util.HexFormat;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 外部图片转存：经 {@link SafeImageFetcher} 抓取（与校验同一套 SSRF 防护），按文件头识别格式（JPEG / PNG / GIF / WebP），
 * 重新解码并与校验结果比对（防两次请求之间换图），写入对象存储 key {@code product/listing/{sha256}.{ext}}（同内容同 key，重复转存幂等），返回公开地址。
 */
@Component
class ObjectStorageListingImageStore implements ListingImageStore {

    private static final Logger log = LoggerFactory.getLogger(ObjectStorageListingImageStore.class);

    private final SafeImageFetcher fetcher;
    private final ObjectStorage storage;
    private final HttpListingImageInspector inspector;

    ObjectStorageListingImageStore(
            SafeImageFetcher fetcher, ObjectStorage storage, HttpListingImageInspector inspector) {
        this.fetcher = fetcher;
        this.storage = storage;
        this.inspector = inspector;
    }

    @Override
    public Optional<String> rehost(String externalUrl) {
        SafeImageFetcher.Fetched f = fetcher.fetch(externalUrl);
        if (!f.ok()) {
            return Optional.empty();
        }
        String[] type = sniff(f.bytes());
        if (type == null || !sameAsValidated(externalUrl, f.bytes())) {
            return Optional.empty();
        }
        String key = "product/listing/" + Hashes.sha256Hex(f.bytes()) + "." + type[0];
        try {
            storage.put(key, type[1], f.bytes());
        } catch (RuntimeException e) {
            log.warn(
                    "listing image rehost failed key={} error={}",
                    key,
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
        return Optional.of(storage.publicUrl(key));
    }

    /**
     * 上传图片转存到公开前缀（变更 iteration-4 #384）：读回私有上传对象，须与校验结果是同一张图（预签名 PUT 有效期内可能被覆盖），
     * 写入 {@code product/listing/{sha256}.{ext}}。
     */
    @Override
    public Optional<String> rehostUpload(long sellerId, String uploadId) {
        byte[] bytes = inspector.uploadBytes(sellerId, uploadId);
        String[] type = bytes == null ? null : sniff(bytes);
        if (type == null) {
            return Optional.empty();
        }
        ImageCheck now = HttpListingImageInspector.analyze(bytes);
        ImageCheck validated = inspector.inspectUpload(sellerId, uploadId);
        if (!sameImage(now, validated)) {
            log.info("listing upload changed after validation uploadId={}", uploadId);
            return Optional.empty();
        }
        String key = "product/listing/" + Hashes.sha256Hex(bytes) + "." + type[0];
        try {
            storage.put(key, type[1], bytes);
        } catch (RuntimeException e) {
            log.warn(
                    "listing upload rehost failed key={} error={}",
                    key,
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
        return Optional.of(storage.publicUrl(key));
    }

    static boolean sameImage(ImageCheck now, ImageCheck validated) {
        return now.fetched()
                && validated.fetched()
                && now.width() == validated.width()
                && now.height() == validated.height()
                && now.whiteBorderPermille() == validated.whiteBorderPermille()
                && now.whiteCorners() == validated.whiteCorners();
    }

    /**
     * 转存的字节必须与校验时看到的是同一张图（对方可能在两次请求之间换图，而快速通道没有人工复核）：
     * 重新解码，尺寸与主图白底比例须与校验结果（同一检查器、缓存内即首次结果）一致。
     */
    private boolean sameAsValidated(String url, byte[] bytes) {
        ImageCheck now = HttpListingImageInspector.analyze(bytes);
        ImageCheck validated = inspector.inspectUrl(url);
        boolean same = now.fetched()
                && validated.fetched()
                && now.width() == validated.width()
                && now.height() == validated.height()
                && now.whiteBorderPermille() == validated.whiteBorderPermille()
                && now.whiteCorners() == validated.whiteCorners();
        if (!same) {
            log.info(
                    "listing image changed after validation host={}",
                    java.net.URI.create(url.trim()).getHost());
        }
        return same;
    }

    /** 按文件头识别：返回 {扩展名, Content-Type}，不认识返回 null。 */
    static String[] sniff(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return new String[] {"jpg", "image/jpeg"};
        }
        if (b.length >= 8 && HexFormat.of().formatHex(b, 0, 8).equals("89504e470d0a1a0a")) {
            return new String[] {"png", "image/png"};
        }
        if (b.length >= 6 && new String(b, 0, 6, java.nio.charset.StandardCharsets.US_ASCII).matches("GIF8[79]a")) {
            return new String[] {"gif", "image/gif"};
        }
        if (b.length >= 12
                && new String(b, 0, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF")
                && new String(b, 8, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP")) {
            return new String[] {"webp", "image/webp"};
        }
        return null;
    }
}
