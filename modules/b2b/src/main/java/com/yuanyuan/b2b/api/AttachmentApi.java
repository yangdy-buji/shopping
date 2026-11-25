package com.yuanyuan.b2b.api;

/** 询盘附件（设计 22-B2B 贸易站 §5.2）：上传到私有对象存储，24 小时没被询盘引用即清理。 */
public interface AttachmentApi {

    /**
     * PDF、PNG、JPEG、WebP、XLSX、DOCX，按内容判定。类型不符 B2B_UPLOAD_TYPE；超过 b2b.upload.max-bytes 的 B2B_UPLOAD_TOO_LARGE；
     * 同一来源未引用的太多 COMMON_RATE_LIMITED；没有对象存储 COMMON_UNAVAILABLE。
     */
    UploadReceipt upload(String fileName, byte[] bytes, String ip);

    /** 后台下载：返回内容与按内容判定的类型（调用方一律以 attachment 下发、不预览）。未引用、已删除、不存在 B2B_NOT_FOUND。调用方先核对商机可见范围并写审计。 */
    AttachmentContent read(long attachmentId, long operatorId);

    record UploadReceipt(String uploadToken, String fileName, long size) {

        @Override
        public String toString() {
            return "UploadReceipt[size=" + size + "]";
        }
    }

    /** @param opportunityNo 所属商机，供调用方核对路径与可见范围 */
    record AttachmentContent(
            long attachmentId,
            String opportunityNo,
            String inquiryNo,
            String fileName,
            String contentType,
            byte[] bytes) {

        @Override
        public String toString() {
            return "AttachmentContent[attachmentId=" + attachmentId + "]";
        }
    }
}
