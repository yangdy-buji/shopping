package com.yuanyuan.b2b.domain;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 附件类型只按内容判定（文件头；Office 文件看 zip 里的 {@code [Content_Types].xml}），不看扩展名与上传者给的类型。
 * zip 按中央目录枚举、与本地头逐条核对、前后不许有多余字节（{@link OfficeZip}）；条目数或累计解压字节超限即拒绝（zip 炸弹）。带宏的 Office 文件不收。
 * 不做病毒扫描（设计 22-B2B 贸易站 §5.2），后台只能以附件下载。
 */
public final class AttachmentSniffer {

    static final int MAX_ENTRIES = 2000;
    static final long MAX_INFLATED = 100L * 1024 * 1024;
    private static final int MAX_CONTENT_TYPES = 1024 * 1024;
    private static final String CONTENT_TYPES = "[Content_Types].xml";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final Pattern CONTENT_TYPE_ATTR = Pattern.compile("ContentType\\s*=\\s*[\"']([^\"']*)[\"']");
    private static final String XLSX_MAIN = AttachmentType.XLSX.contentType() + ".main+xml";
    private static final String DOCX_MAIN = AttachmentType.DOCX.contentType() + ".main+xml";

    private AttachmentSniffer() {}

    public static Optional<AttachmentType> sniff(byte[] b) {
        if (b == null || b.length < 12) {
            return Optional.empty();
        }
        if (startsWith(b, "%PDF-".getBytes(StandardCharsets.US_ASCII))) {
            return Optional.of(AttachmentType.PDF);
        }
        if (startsWith(b, PNG)) {
            return Optional.of(AttachmentType.PNG);
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return Optional.of(AttachmentType.JPEG);
        }
        if (startsWith(b, "RIFF".getBytes(StandardCharsets.US_ASCII))
                && Arrays.equals(Arrays.copyOfRange(b, 8, 12), "WEBP".getBytes(StandardCharsets.US_ASCII))) {
            return Optional.of(AttachmentType.WEBP);
        }
        if (b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4) {
            return office(b);
        }
        return Optional.empty();
    }

    private static Optional<AttachmentType> office(byte[] b) {
        OfficeZip.Content zip;
        try {
            zip = OfficeZip.read(b, CONTENT_TYPES, MAX_CONTENT_TYPES, MAX_ENTRIES, MAX_INFLATED);
        } catch (OfficeZip.InvalidZipException e) {
            return Optional.empty();
        }
        boolean macro =
                zip.names().stream().anyMatch(n -> n.toLowerCase(Locale.ROOT).endsWith("vbaproject.bin"));
        return macro || zip.wanted() == null ? Optional.empty() : mainType(zip.wanted());
    }

    /** 不解析 XML（没有外部实体问题），只取 ContentType 属性值。 */
    private static Optional<AttachmentType> mainType(byte[] xml) {
        boolean xlsx = false;
        boolean docx = false;
        Matcher m = CONTENT_TYPE_ATTR.matcher(new String(xml, StandardCharsets.UTF_8));
        while (m.find()) {
            String type = m.group(1).strip();
            if (type.toLowerCase(Locale.ROOT).contains("macroenabled")) {
                return Optional.empty();
            }
            xlsx |= XLSX_MAIN.equalsIgnoreCase(type);
            docx |= DOCX_MAIN.equalsIgnoreCase(type);
        }
        if (xlsx == docx) {
            return Optional.empty();
        }
        return Optional.of(xlsx ? AttachmentType.XLSX : AttachmentType.DOCX);
    }

    private static boolean startsWith(byte[] b, byte[] head) {
        return b.length >= head.length && Arrays.equals(Arrays.copyOf(b, head.length), head);
    }
}
