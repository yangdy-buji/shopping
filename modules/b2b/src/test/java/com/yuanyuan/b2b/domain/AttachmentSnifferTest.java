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

    // ---------- 第二份目录 / 名字藏在注释、扩展字段、zip64 里 ----------

    record Part(byte[] name, byte[] data, byte[] localExtra, byte[] centralExtra, byte[] comment) {
        static Part of(String name, byte[] data) {
            return new Part(name.getBytes(StandardCharsets.UTF_8), data, new byte[0], new byte[0], new byte[0]);
        }

        Part extras(byte[] local, byte[] central) {
            return new Part(name, data, local, central, comment);
        }

        Part comment(byte[] c) {
            return new Part(name, data, localExtra, centralExtra, c);
        }
    }

    static java.nio.ByteBuffer le(int size) {
        return java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    }

    static int crc(byte[] d) {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(d);
        return (int) c.getValue();
    }

    static byte[] local(Part p, int flags) {
        return le(30 + p.name().length + p.localExtra().length + p.data().length)
                .putInt(0x04034b50)
                .putShort((short) 20)
                .putShort((short) flags)
                .putShort((short) 0)
                .putInt(0x21_0000)
                .putInt(crc(p.data()))
                .putInt(p.data().length)
                .putInt(p.data().length)
                .putShort((short) p.name().length)
                .putShort((short) p.localExtra().length)
                .put(p.name())
                .put(p.localExtra())
                .put(p.data())
                .array();
    }

    static byte[] central(Part p, int flags, int offset) {
        return le(46 + p.name().length + p.centralExtra().length + p.comment().length)
                .putInt(0x02014b50)
                .putShort((short) 20)
                .putShort((short) 20)
                .putShort((short) flags)
                .putShort((short) 0)
                .putInt(0x21_0000)
                .putInt(crc(p.data()))
                .putInt(p.data().length)
                .putInt(p.data().length)
                .putShort((short) p.name().length)
                .putShort((short) p.centralExtra().length)
                .putShort((short) p.comment().length)
                .putShort((short) 0)
                .putShort((short) 0)
                .putInt(0)
                .putInt(offset)
                .put(p.name())
                .put(p.centralExtra())
                .put(p.comment())
                .array();
    }

    static byte[] end(int count, int size, int offset) {
        return le(22).putInt(0x06054b50)
                .putInt(0)
                .putShort((short) count)
                .putShort((short) count)
                .putInt(size)
                .putInt(offset)
                .putShort((short) 0)
                .array();
    }

    static byte[] raw(Part... parts) {
        byte[] body = new byte[0];
        byte[] dir = new byte[0];
        for (Part p : parts) {
            dir = concat(dir, central(p, 0, body.length));
            body = concat(body, local(p, 0));
        }
        return concat(body, dir, end(parts.length, dir.length, body.length));
    }

    static Part types(String mainType) {
        return Part.of(
                "[Content_Types].xml",
                ("<Types><Override ContentType=\"" + mainType + "\"/></Types>").getBytes(StandardCharsets.UTF_8));
    }

    static Part docxTypes() {
        return types(AttachmentType.DOCX.contentType() + MAIN);
    }

    static byte[] extra(int id, byte[] value) {
        return le(4 + value.length)
                .putShort((short) id)
                .putShort((short) value.length)
                .put(value)
                .array();
    }

    /**
     * 样例 z64_comment / z64_extra：干净的 docx，第二份（带宏的）目录、zip64 EOCD 与定位记录藏在最后一条中央目录的注释或扩展字段里，
     * 定位记录正好在 EOCD 前 20 字节——认 zip64 的软件读到的是带宏的那份。
     */
    static byte[] hiddenZip64(boolean inComment, boolean withLocator) {
        Part types = docxTypes();
        byte[] first = local(types, 0);
        String carrier = "word/media/a.bin";
        Part[] evil = {
            types("application/vnd.ms-word.document.macroEnabled" + MAIN),
            Part.of("word/vbaProject.bin", "MACRO".getBytes(StandardCharsets.UTF_8))
        };
        int at = first.length + 30 + carrier.length();
        byte[] blob = new byte[0];
        byte[] alt = new byte[0];
        for (Part e : evil) {
            alt = concat(alt, central(e, 0, at + blob.length));
            blob = concat(blob, local(e, 0));
        }
        Part holder = Part.of(carrier, blob);
        byte[] body = concat(first, local(holder, 0));
        byte[] c1 = central(types, 0, 0);
        int altPos = body.length + c1.length + 46 + carrier.length() + (inComment ? 0 : 4);
        byte[] end64 = le(56).putInt(0x06064b50)
                .putLong(44)
                .putShort((short) 45)
                .putShort((short) 45)
                .putInt(0)
                .putInt(0)
                .putLong(2)
                .putLong(2)
                .putLong(alt.length)
                .putLong(altPos)
                .array();
        byte[] locator = withLocator
                ? le(20).putInt(0x07064b50)
                        .putInt(0)
                        .putLong(altPos + alt.length)
                        .putInt(1)
                        .array()
                : new byte[0];
        byte[] payload = concat(alt, end64, locator);
        Part hiding = inComment ? holder.comment(payload) : holder.extras(new byte[0], extra(0xCAFE, payload));
        byte[] dir = concat(c1, central(hiding, 0, first.length));
        return concat(body, dir, end(2, dir.length, body.length));
    }

    @Test
    void aSecondDirectoryHiddenBehindZip64IsRejected() {
        assertThat(AttachmentSniffer.sniff(hiddenZip64(true, true))).isEmpty();
        assertThat(AttachmentSniffer.sniff(hiddenZip64(false, true))).isEmpty();
        // 条目注释本身就不收
        assertThat(AttachmentSniffer.sniff(hiddenZip64(true, false))).isEmpty();
        assertThat(AttachmentSniffer.sniff(
                        raw(docxTypes(), Part.of("a.xml", new byte[3]).comment(new byte[] {1}))))
                .isEmpty();
    }

    /** 样例 upath：名字是无害的图片，Unicode 名字扩展字段写着 vbaProject.bin。 */
    @Test
    void extraFieldsThatReplaceTheNameOrSizesAreRejected() {
        byte[] name = "word/media/a.bin".getBytes(StandardCharsets.UTF_8);
        byte[] other = "word/vbaProject.bin".getBytes(StandardCharsets.UTF_8);
        byte[] upath = extra(
                0x7075,
                le(5 + other.length).put((byte) 1).putInt(crc(name)).put(other).array());
        Part p = Part.of("word/media/a.bin", new byte[] {1, 2, 3});
        for (byte[] bad : new byte[][] {upath, extra(0x0001, new byte[16]), extra(0x6375, new byte[5])}) {
            assertThat(AttachmentSniffer.sniff(raw(docxTypes(), p.extras(bad, bad))))
                    .isEmpty();
            assertThat(AttachmentSniffer.sniff(raw(docxTypes(), p.extras(bad, new byte[0]))))
                    .isEmpty();
            assertThat(AttachmentSniffer.sniff(raw(docxTypes(), p.extras(new byte[0], bad))))
                    .isEmpty();
            // 藏在一个无害的后面也一样
            byte[] after = concat(extra(0xA220, new byte[8]), bad);
            assertThat(AttachmentSniffer.sniff(raw(docxTypes(), p.extras(after, after))))
                    .isEmpty();
        }
    }

    @Test
    void extraFieldsMustBeWellFormedAndOfficePaddingIsAllowed() {
        Part p = Part.of("a.xml", new byte[] {1, 2, 3});
        byte[] padding = extra(0xA220, new byte[500]);
        assertThat(AttachmentSniffer.sniff(raw(docxTypes().extras(padding, new byte[0]), p)))
                .contains(AttachmentType.DOCX);
        for (byte[] bad : new byte[][] {{1}, {1, 2, 3}, {(byte) 0xFE, (byte) 0xCA, 9, 0, 1}}) {
            assertThat(AttachmentSniffer.sniff(raw(docxTypes(), p.extras(bad, new byte[0]))))
                    .isEmpty();
            assertThat(AttachmentSniffer.sniff(raw(docxTypes(), p.extras(new byte[0], bad))))
                    .isEmpty();
        }
    }

    @Test
    void nulInANameAndStoredEntriesWithADescriptorAreRejected() {
        assertThat(AttachmentSniffer.sniff(raw(docxTypes(), Part.of("word/vbaProject.bin\0.png", new byte[] {1}))))
                .isEmpty();
        Part p = docxTypes();
        byte[] descriptor = le(16).putInt(0x08074b50)
                .putInt(crc(p.data()))
                .putInt(p.data().length)
                .putInt(p.data().length)
                .array();
        byte[] body = concat(local(p, 8), descriptor);
        byte[] dir = central(p, 8, 0);
        assertThat(AttachmentSniffer.sniff(concat(body, dir, end(1, dir.length, body.length))))
                .isEmpty();
        assertThat(AttachmentSniffer.sniff(raw(p))).contains(AttachmentType.DOCX);
    }
}
