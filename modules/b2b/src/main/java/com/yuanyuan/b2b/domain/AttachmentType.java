package com.yuanyuan.b2b.domain;

import java.util.Set;

/** 允许的附件类型；下载时的 content-type 只用这里的值，不用上传者给的。 */
public enum AttachmentType {
    PDF("application/pdf", Set.of("pdf")),
    PNG("image/png", Set.of("png")),
    JPEG("image/jpeg", Set.of("jpg", "jpeg")),
    WEBP("image/webp", Set.of("webp")),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", Set.of("xlsx")),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document", Set.of("docx"));

    private final String contentType;
    private final Set<String> extensions;

    AttachmentType(String contentType, Set<String> extensions) {
        this.contentType = contentType;
        this.extensions = extensions;
    }

    public String contentType() {
        return contentType;
    }

    public Set<String> extensions() {
        return extensions;
    }

    /** 对象键用的扩展名。 */
    public String extension() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
