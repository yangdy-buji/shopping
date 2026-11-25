package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AttachmentSnifferTest {

    static final String MAIN = ".main+xml";

    static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue());
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }

    static byte[] office(String mainType, Map<String, byte[]> extra) throws IOException {
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put(
                "[Content_Types].xml",
                ("<?xml version=\"1.0\"?><Types><Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                                + "<Override PartName=\"/main.xml\" ContentType=\"" + mainType + "\"/></Types>")
                        .getBytes(StandardCharsets.UTF_8));
        m.put("main.xml", "<x/>".getBytes(StandardCharsets.UTF_8));
        m.putAll(extra);
        return zip(m);
    }

    static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void knownHeadersAreRecognised() throws IOException {
        assertThat(AttachmentSniffer.sniff(ascii("%PDF-1.7\n%abcdefgh"))).contains(AttachmentType.PDF);
        assertThat(AttachmentSniffer.sniff(ascii("\u0089PNG\r\n\u001a\n0000IHDR")))
                .contains(AttachmentType.PNG);
        assertThat(AttachmentSniffer.sniff(ascii("\u00ff\u00d8\u00ff\u00e0000JFIF000")))
                .contains(AttachmentType.JPEG);
        assertThat(AttachmentSniffer.sniff(ascii("RIFF0000WEBPVP8 "))).contains(AttachmentType.WEBP);
        assertThat(AttachmentSniffer.sniff(office(AttachmentType.XLSX.contentType() + MAIN, Map.of())))
                .contains(AttachmentType.XLSX);
        assertThat(AttachmentSniffer.sniff(office(AttachmentType.DOCX.contentType() + MAIN, Map.of())))
                .contains(AttachmentType.DOCX);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "MZ\u0090000000000000000000",
                "<html><script>alert(1)</script></html>",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"/>",
                " %PDF-1.7 not at the start",
                "RIFF0000WAVEfmt 0000",
                "GIF89a0000000000000",
                "#!/bin/sh\necho hello world"
            })
    void anythingElseIsRejected(String content) {
        assertThat(AttachmentSniffer.sniff(ascii(content))).isEmpty();
    }

    @Test
    void emptyAndShortFilesAreRejected() {
        assertThat(AttachmentSniffer.sniff(null)).isEmpty();
        assertThat(AttachmentSniffer.sniff(new byte[0])).isEmpty();
        assertThat(AttachmentSniffer.sniff(ascii("%PDF-"))).isEmpty();
    }

    @Test
    void plainZipAndOtherOfficeTypesAreRejected() throws IOException {
        assertThat(AttachmentSniffer.sniff(zip(Map.of("a.exe", new byte[32])))).isEmpty();
        assertThat(AttachmentSniffer.sniff(office(
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation" + MAIN, Map.of())))
                .isEmpty();
        // 两个主类型：不知道打开的是哪个
        byte[] both = zip(Map.of(
                "[Content_Types].xml",
                ("<Types><Override ContentType=\"" + AttachmentType.XLSX.contentType() + MAIN
                                + "\"/><Override ContentType='" + AttachmentType.DOCX.contentType() + MAIN
                                + "'/></Types>")
                        .getBytes(StandardCharsets.UTF_8)));
        assertThat(AttachmentSniffer.sniff(both)).isEmpty();
    }

    @Test
    void macroEnabledFilesAreRejected() throws IOException {
        assertThat(AttachmentSniffer.sniff(office("application/vnd.ms-excel.sheet.macroEnabled" + MAIN, Map.of())))
                .isEmpty();
        assertThat(AttachmentSniffer.sniff(
                        office(AttachmentType.XLSX.contentType() + MAIN, Map.of("xl/vbaProject.bin", new byte[16]))))
                .isEmpty();
    }

    @Test
    void zipBombIsRejectedByInflatedSizeNotByDeclaredSize() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] zeros = new byte[1024 * 1024];
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.putNextEntry(new ZipEntry("[Content_Types].xml"));
            z.write(("<Types><Override ContentType=\"" + AttachmentType.XLSX.contentType() + MAIN + "\"/></Types>")
                    .getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("xl/sheet1.xml"));
            for (int i = 0; i < AttachmentSniffer.MAX_INFLATED / zeros.length + 1; i++) {
                z.write(zeros);
            }
            z.closeEntry();
        }
        // 压缩后很小，能过上传大小限制
        assertThat(out.size()).isLessThan(1024 * 1024);
        assertThat(AttachmentSniffer.sniff(out.toByteArray())).isEmpty();
    }

    @Test
    void tooManyEntriesAreRejected() throws IOException {
        Map<String, byte[]> extra = new LinkedHashMap<>();
        for (int i = 0; i < AttachmentSniffer.MAX_ENTRIES; i++) {
            extra.put("xl/media/" + i + ".xml", new byte[] {1});
        }
        assertThat(AttachmentSniffer.sniff(office(AttachmentType.XLSX.contentType() + MAIN, extra)))
                .isEmpty();
    }

    @Test
    void hugeContentTypesAndBrokenZipAreRejected() throws IOException {
        byte[] huge = new byte[2 * 1024 * 1024];
        assertThat(AttachmentSniffer.sniff(zip(Map.of("[Content_Types].xml", huge))))
                .isEmpty();
        byte[] ok = office(AttachmentType.XLSX.contentType() + MAIN, Map.of());
        byte[] cut = java.util.Arrays.copyOf(ok, 60);
        assertThat(AttachmentSniffer.sniff(cut)).isEmpty();
    }

    @Test
    void namesAreCleanedAndMustMatchTheContent() {
        assertThat(AttachmentNames.clean("logo.pdf", AttachmentType.PDF)).isEqualTo("logo.pdf");
        assertThat(AttachmentNames.clean("C:\\dir\\..\\图稿 v2.JPEG", AttachmentType.JPEG))
                .isEqualTo("图稿 v2.jpeg");
        assertThat(AttachmentNames.clean("../../etc/passwd", AttachmentType.PDF))
                .isEqualTo("passwd.pdf");
        assertThat(AttachmentNames.clean("a\u202efdp.exe", AttachmentType.PDF)).isEmpty();
        assertThat(AttachmentNames.clean("invoice.pdf.exe", AttachmentType.PDF)).isEmpty();
        assertThat(AttachmentNames.clean("photo.png", AttachmentType.PDF)).isEmpty();
        assertThat(AttachmentNames.clean("a\r\nSet-Cookie: x\".pdf", AttachmentType.PDF))
                .isEqualTo("aSet-Cookie x.pdf");
        assertThat(AttachmentNames.clean(null, AttachmentType.PNG)).isEqualTo("attachment.png");
        assertThat(AttachmentNames.clean(".pdf", AttachmentType.PDF)).isEqualTo("attachment.pdf");
        assertThat(AttachmentNames.clean("长".repeat(300) + ".pdf", AttachmentType.PDF))
                .hasSize(AttachmentNames.MAX_LENGTH)
                .endsWith(".pdf");
    }

    // ---------- 结构：一个字节都不许在「本地条目 + 中央目录 + EOCD」之外 ----------

    static byte[] docx() throws IOException {
        return office(AttachmentType.DOCX.contentType() + MAIN, Map.of("word/document.xml", new byte[2000]));
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    static int eocd(byte[] b) {
        for (int p = b.length - 22; p >= 0; p--) {
            if (u32(b, p) == 0x06054b50L) {
                return p;
            }
        }
        throw new AssertionError("no eocd");
    }

    static long u32(byte[] b, int p) {
        return (b[p] & 0xFFL) | (b[p + 1] & 0xFFL) << 8 | (b[p + 2] & 0xFFL) << 16 | (b[p + 3] & 0xFFL) << 24;
    }

    static void put32(byte[] b, int p, long v) {
        for (int i = 0; i < 4; i++) {
            b[p + i] = (byte) (v >>> (8 * i));
        }
    }

    /** 像 zip -A 那样把偏移改到拼接后的位置。 */
    static byte[] shifted(byte[] zip, int by) {
        byte[] b = zip.clone();
        int e = eocd(b);
        int at = (int) u32(b, e + 16);
        put32(b, e + 16, at + (long) by);
        while (u32(b, at) == 0x02014b50L) {
            put32(b, at + 42, u32(b, at + 42) + by);
            at += 46 + (b[at + 28] & 0xFF) + (b[at + 30] & 0xFF) + (b[at + 32] & 0xFF);
        }
        return b;
    }

    @Test
    void aCleanDocumentFollowedByAnotherZipIsRejected() throws IOException {
        byte[] exe = zip(Map.of("setup.exe", "MZ payload".getBytes(StandardCharsets.UTF_8)));
        byte[] macro = office(
                "application/vnd.ms-word.document.macroEnabled" + MAIN, Map.of("word/vbaProject.bin", new byte[64]));
        for (byte[] other : new byte[][] {exe, macro, docx()}) {
            assertThat(AttachmentSniffer.sniff(concat(docx(), other))).isEmpty();
            assertThat(AttachmentSniffer.sniff(concat(other, docx()))).isEmpty();
            assertThat(AttachmentSniffer.sniff(concat(docx(), shifted(other, docx().length))))
                    .isEmpty();
            assertThat(AttachmentSniffer.sniff(concat(other, shifted(docx(), other.length))))
                    .isEmpty();
        }
        assertThat(AttachmentSniffer.sniff(docx())).contains(AttachmentType.DOCX);
    }

    @Test
    void bytesBeforeBetweenOrAfterAreRejected() throws IOException {
        byte[] ok = docx();
        assertThat(AttachmentSniffer.sniff(concat(ok, new byte[] {0}))).isEmpty();
        assertThat(AttachmentSniffer.sniff(concat("PK\u0003\u0004junk".getBytes(StandardCharsets.ISO_8859_1), ok)))
                .isEmpty();
        // 中央目录之前塞一段：偏移照实改，仍然不收
        int e = eocd(ok);
        int dir = (int) u32(ok, e + 16);
        byte[] tail = java.util.Arrays.copyOfRange(ok, dir, ok.length);
        put32(tail, e - dir + 16, dir + 8L);
        assertThat(AttachmentSniffer.sniff(concat(java.util.Arrays.copyOf(ok, dir), new byte[8], tail)))
                .isEmpty();
    }

    @Test
    void aDeclaredZipCommentIsAccepted() throws IOException {
        byte[] withComment = concat(docx(), "hello".getBytes(StandardCharsets.UTF_8));
        withComment[eocd(docx()) + 20] = 5;
        assertThat(AttachmentSniffer.sniff(withComment)).contains(AttachmentType.DOCX);
    }

    @Test
    void localHeadersMustMatchTheDirectory() throws IOException {
        // 本地头里的名字与目录不同：流式读的软件看到的是另一个文件
        byte[] renamed = docx();
        renamed[30] = 'X';
        assertThat(AttachmentSniffer.sniff(renamed)).isEmpty();
        // 目录少列一条：多出来的本地条目没人管
        byte[] ok = docx();
        int e = eocd(ok);
        int dir = (int) u32(ok, e + 16);
        int last = dir;
        for (int at = dir; u32(ok, at) == 0x02014b50L; ) {
            last = at;
            at += 46 + (ok[at + 28] & 0xFF) + (ok[at + 30] & 0xFF) + (ok[at + 32] & 0xFF);
        }
        byte[] hidden = concat(java.util.Arrays.copyOf(ok, last), java.util.Arrays.copyOfRange(ok, e, ok.length));
        int he = eocd(hidden);
        hidden[he + 8]--;
        hidden[he + 10]--;
        put32(hidden, he + 12, last - (long) dir);
        assertThat(AttachmentSniffer.sniff(hidden)).isEmpty();
        // 目录里声明的大小与实际不符
        byte[] lied = docx();
        put32(lied, dir + 24, 1);
        assertThat(AttachmentSniffer.sniff(lied)).isEmpty();
        // 加密标记
        byte[] encrypted = docx();
        encrypted[dir + 8] |= 1;
        assertThat(AttachmentSniffer.sniff(encrypted)).isEmpty();
    }

    @Test
    void namesThatDifferOnlyByCaseAreRejected() throws IOException {
        assertThat(AttachmentSniffer.sniff(
                        office(AttachmentType.DOCX.contentType() + MAIN, Map.of("[content_types].xml", new byte[10]))))
                .isEmpty();
    }

    /** 不带数据描述符、不压缩的条目（大小写在本地头里）也是常见写法。 */
    @Test
    void storedEntriesWithoutDescriptorsAreAccepted() throws IOException {
        byte[] types = ("<Types><Override ContentType=\"" + AttachmentType.XLSX.contentType() + MAIN + "\"/></Types>")
                .getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            ZipEntry e = new ZipEntry("[Content_Types].xml");
            e.setMethod(ZipEntry.STORED);
            e.setSize(types.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(types);
            e.setCrc(crc.getValue());
            z.putNextEntry(e);
            z.write(types);
            z.closeEntry();
        }
        assertThat(AttachmentSniffer.sniff(out.toByteArray())).contains(AttachmentType.XLSX);
    }
}
