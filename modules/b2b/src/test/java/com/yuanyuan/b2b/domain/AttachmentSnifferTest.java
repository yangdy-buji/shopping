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
}
