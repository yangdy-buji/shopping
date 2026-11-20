package com.yuanyuan.product.api;

/**
 * 按地址安全抓取外部图片并转存到平台对象存储（平台 SPI 计划 G1b，platform-spi #730）：供素材库等其他模块转存供应商图片，
 * 与发品协议按 URL 抓图同一套抓取器（只允许 http / https；拒绝内网、回环、链路本地与保留地址，防 DNS rebinding；15 MB；超时；
 * 重定向最多 3 跳且逐跳复查），格式按文件头识别（JPEG / PNG / GIF / WebP），必须能解码（像素上限同发品）。
 *
 * <p>对象 key = {@code keyPrefix + sha256 + "." + 扩展名}（按内容寻址：同一内容只存一份，重复转存幂等）。keyPrefix 必须落在
 * {@code ObjectStorage.PUBLIC_PREFIXES} 之内（返回的是公开地址），格式为小写字母、数字、{@code - _ /}，以 {@code /} 结尾，
 * 不合法抛 {@link ProductError#PRODUCT_IMAGE_INGEST_INVALID}。
 *
 * <p>网络 I/O，不要在事务里调用。
 */
public interface ImageIngestApi {

    /**
     * 抓取并转存。
     *
     * @param url 外部图片地址
     * @param keyPrefix 对象前缀，如 {@code assets/}
     */
    IngestResult ingest(String url, String keyPrefix);

    enum Outcome {
        /** 已转存。 */
        STORED,
        /** 不可重试：地址被拒（内网 / 保留地址、协议或主机不合法）、不是可接受的图片、超过大小或像素上限、4xx。 */
        REJECTED,
        /** 可能是临时故障，可稍后重试：网络、超时、5xx、408 / 429、对象存储写入失败。 */
        FAILED
    }

    /**
     * 拒绝或失败的原因码（不含地址，可写日志与库）。
     */
    enum Failure {
        BLOCKED_ADDRESS,
        INVALID_URL,
        TOO_LARGE,
        NOT_AN_IMAGE,
        HTTP_ERROR,
        FETCH_ERROR,
        STORAGE_ERROR
    }

    /**
     * @param objectKey 对象 key（仅 STORED）
     * @param publicUrl 公开地址（仅 STORED）
     * @param sha256 内容 SHA-256 小写十六进制（仅 STORED）
     * @param contentType 按文件头识别的类型，如 image/jpeg（仅 STORED）
     * @param failure 原因码（STORED 时为空）
     * @param detail 英文简述，不含地址（STORED 时为空）
     */
    record IngestResult(
            Outcome outcome,
            String objectKey,
            String publicUrl,
            int width,
            int height,
            String sha256,
            String contentType,
            long sizeBytes,
            Failure failure,
            String detail) {

        public static IngestResult stored(
                String objectKey,
                String publicUrl,
                int width,
                int height,
                String sha256,
                String contentType,
                long sizeBytes) {
            return new IngestResult(
                    Outcome.STORED, objectKey, publicUrl, width, height, sha256, contentType, sizeBytes, null, null);
        }

        public static IngestResult rejected(Failure failure, String detail) {
            return new IngestResult(Outcome.REJECTED, null, null, 0, 0, null, null, 0, failure, detail);
        }

        public static IngestResult failed(Failure failure, String detail) {
            return new IngestResult(Outcome.FAILED, null, null, 0, 0, null, null, 0, failure, detail);
        }

        public boolean ok() {
            return outcome == Outcome.STORED;
        }
    }
}
