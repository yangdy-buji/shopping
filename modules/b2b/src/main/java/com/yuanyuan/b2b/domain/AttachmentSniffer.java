package com.yuanyuan.b2b.domain;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 附件类型只按内容判定（文件头；Office 文件看 zip 里的 {@code [Content_Types].xml}），不看扩展名与上传者给的类型。
 * 解压逐条计数，不信条目头里声明的大小；条目数或累计解压字节超限即拒绝（zip 炸弹）。带宏的 Office 文件不收。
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
        byte[] contentTypes = null;
        int entries = 0;
        long inflated = 0;
        byte[] buf = new byte[16 * 1024];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(b))) {
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                if (++entries > MAX_ENTRIES
                        || e.getName().toLowerCase(Locale.ROOT).endsWith("vbaproject.bin")) {
                    return Optional.empty();
                }
                boolean wanted = CONTENT_TYPES.equals(e.getName());
                if (wanted && contentTypes != null) {
                    // 同名两份：不同的软件读到的不是同一份
                    return Optional.empty();
                }
                ByteArrayOutputStream out = wanted ? new ByteArrayOutputStream() : null;
                for (int n = zip.read(buf); n >= 0; n = zip.read(buf)) {
                    inflated += n;
                    if (inflated > MAX_INFLATED) {
                        return Optional.empty();
                    }
                    if (out != null) {
                        if (out.size() + n > MAX_CONTENT_TYPES) {
                            return Optional.empty();
                        }
                        out.write(buf, 0, n);
                    }
                }
                if (out != null) {
                    contentTypes = out.toByteArray();
                }
            }
        } catch (IOException | IllegalArgumentException ex) {
            // 损坏的 zip；条目名不是合法编码时 ZipInputStream 抛 IllegalArgumentException
            return Optional.empty();
        }
        return contentTypes == null ? Optional.empty() : mainType(contentTypes);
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
