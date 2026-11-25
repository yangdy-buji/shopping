package com.yuanyuan.b2b.domain;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * 上传的 Office 文件（zip）的严格读取：按中央目录枚举，本地头必须与它逐条一致，整个文件恰好由「本地条目 + 中央目录 + EOCD（含注释）」首尾相接组成，
 * 没有一个字节不属于其中——拼接的第二个 zip、前后附加的可执行文件、只在本地头里出现的条目都不收（不同软件会读到不同的内容）。
 * 不留任何能让另一个软件读到另一份目录或名字的地方：zip64 定位记录、条目注释、zip64 / Unicode 名字与注释扩展字段都不收，扩展字段须能按
 * 「id + 长度 + 内容」恰好切完。解压量按实际解压计，不信声明的大小；不收加密、分卷、deflate 以外的压缩、不压缩却带数据描述符的条目。
 */
final class OfficeZip {

    private static final int LOCAL = 0x04034b50;
    private static final int CENTRAL = 0x02014b50;
    private static final int EOCD = 0x06054b50;
    private static final int DESCRIPTOR = 0x08074b50;
    private static final int ZIP64_LOCATOR = 0x07064b50;
    private static final int ZIP64_LOCATOR_SIZE = 20;
    /** zip64 大小与偏移、Unicode 名字、Unicode 注释：有的软件用它们替换条目头里的值。 */
    private static final Set<Integer> FORBIDDEN_EXTRAS = Set.of(0x0001, 0x7075, 0x6375);

    private static final int EOCD_SIZE = 22;
    private static final int FLAG_ENCRYPTED = 1 | 1 << 6 | 1 << 13;
    /** 压缩档位与名字编码标记，两处写得不同不影响读到的内容。 */
    private static final int FLAG_HINTS = 1 << 1 | 1 << 2 | 1 << 11;

    private static final int FLAG_DESCRIPTOR = 1 << 3;

    private final byte[] b;
    private final int maxEntries;
    private final long maxInflated;

    private OfficeZip(byte[] b, int maxEntries, long maxInflated) {
        this.b = b;
        this.maxEntries = maxEntries;
        this.maxInflated = maxInflated;
    }

    private record Entry(byte[] name, int flags, int method, long crc, long packed, long size, long offset) {

        String text() {
            return new String(name, StandardCharsets.UTF_8);
        }
    }

    /** 不是规矩的 zip。 */
    static final class InvalidZipException extends Exception {
        InvalidZipException(String reason) {
            super(reason);
        }
    }

    /** @param names 全部条目名 */
    record Content(List<String> names, byte[] wanted) {}

    /** 核对整个文件，返回条目名与 wanted 那一条的内容（没有为 null）；那一条超过 maxWanted 也算不合规。 */
    static Content read(byte[] b, String wanted, int maxWanted, int maxEntries, long maxInflated)
            throws InvalidZipException {
        return new OfficeZip(b, maxEntries, maxInflated).read(wanted, maxWanted);
    }

    private Content read(String wanted, int maxWanted) throws InvalidZipException {
        int eocd = findEocd();
        if (eocd >= ZIP64_LOCATOR_SIZE && u32(eocd - ZIP64_LOCATOR_SIZE) == ZIP64_LOCATOR) {
            throw new InvalidZipException("zip64 locator");
        }
        int disks = u16(eocd + 4) | u16(eocd + 6);
        int count = u16(eocd + 10);
        long dirSize = u32(eocd + 12);
        long dirOffset = u32(eocd + 16);
        if (disks != 0 || u16(eocd + 8) != count || count == 0 || count > maxEntries) {
            throw new InvalidZipException("entries");
        }
        if (dirOffset + dirSize != eocd) {
            throw new InvalidZipException("directory does not end at eocd");
        }
        List<Entry> entries = directory((int) dirOffset, eocd, count);
        entries.sort(Comparator.comparingLong(Entry::offset));
        long at = 0;
        long inflated = 0;
        byte[] found = null;
        List<String> names = new ArrayList<>();
        for (Entry e : entries) {
            if (e.offset() != at) {
                throw new InvalidZipException("gap or overlap");
            }
            int data = localHeader(e);
            long end = data + e.packed();
            if (end > dirOffset) {
                throw new InvalidZipException("data overruns the directory");
            }
            boolean isWanted = wanted.equals(e.text());
            ByteArrayOutputStream out = isWanted ? new ByteArrayOutputStream() : null;
            inflated += unpack(e, data, maxInflated - inflated, out, maxWanted);
            if (isWanted) {
                found = out.toByteArray();
            }
            at = (e.flags() & FLAG_DESCRIPTOR) == 0 ? end : descriptor(e, (int) end);
            names.add(e.text());
        }
        if (at != dirOffset) {
            throw new InvalidZipException("bytes before the directory");
        }
        return new Content(names, found);
    }

    /** 最后一个 EOCD，注释必须正好到文件末尾。 */
    private int findEocd() throws InvalidZipException {
        int lowest = Math.max(0, b.length - EOCD_SIZE - 0xFFFF);
        for (int p = b.length - EOCD_SIZE; p >= lowest; p--) {
            if (u32(p) == EOCD) {
                if (p + EOCD_SIZE + u16(p + 20) != b.length) {
                    throw new InvalidZipException("trailing bytes");
                }
                return p;
            }
        }
        throw new InvalidZipException("no eocd");
    }

    private List<Entry> directory(int from, int to, int count) throws InvalidZipException {
        List<Entry> out = new ArrayList<>(count);
        Set<String> seen = new HashSet<>();
        int p = from;
        for (int i = 0; i < count; i++) {
            need(p, 46, to);
            if (u32(p) != CENTRAL) {
                throw new InvalidZipException("central header");
            }
            int flags = u16(p + 8);
            int method = u16(p + 10);
            long packed = u32(p + 20);
            long size = u32(p + 24);
            int nameLen = u16(p + 28);
            int extraLen = u16(p + 30);
            int commentLen = u16(p + 32);
            long offset = u32(p + 42);
            need(p + 46, nameLen + extraLen + commentLen, to);
            if ((flags & FLAG_ENCRYPTED) != 0 || (method != 0 && method != 8) || u16(p + 34) != 0) {
                throw new InvalidZipException("unsupported entry");
            }
            if (packed == 0xFFFFFFFFL || size == 0xFFFFFFFFL || offset == 0xFFFFFFFFL) {
                throw new InvalidZipException("zip64");
            }
            if (commentLen != 0) {
                throw new InvalidZipException("entry comment");
            }
            extras(p + 46 + nameLen, extraLen);
            Entry e = new Entry(
                    Arrays.copyOfRange(b, p + 46, p + 46 + nameLen), flags, method, u32(p + 16), packed, size, offset);
            if (e.text().indexOf('\0') >= 0) {
                throw new InvalidZipException("nul in name");
            }
            // 大小写或斜杠不同也算同名：有的软件不区分
            if (!seen.add(e.text().replace('\\', '/').toLowerCase(Locale.ROOT))) {
                throw new InvalidZipException("duplicate entry");
            }
            out.add(e);
            p += 46 + nameLen + extraLen + commentLen;
        }
        if (p != to) {
            throw new InvalidZipException("directory size");
        }
        return out;
    }

    /** 本地头须与中央目录一致；返回数据起点。 */
    private int localHeader(Entry e) throws InvalidZipException {
        int p = (int) e.offset();
        need(p, 30, b.length);
        int nameLen = u16(p + 26);
        int extraLen = u16(p + 28);
        need(p + 30, nameLen + extraLen, b.length);
        boolean descriptor = (e.flags() & FLAG_DESCRIPTOR) != 0;
        if (descriptor && e.method() == 0) {
            throw new InvalidZipException("stored with descriptor");
        }
        extras(p + 30 + nameLen, extraLen);
        boolean sameSizes = u32(p + 14) == e.crc() && u32(p + 18) == e.packed() && u32(p + 22) == e.size();
        boolean zeroSizes = u32(p + 14) == 0 && u32(p + 18) == 0 && u32(p + 22) == 0;
        if (u32(p) != LOCAL
                || ((u16(p + 6) ^ e.flags()) & ~FLAG_HINTS) != 0
                || u16(p + 8) != e.method()
                || !Arrays.equals(b, p + 30, p + 30 + nameLen, e.name(), 0, e.name().length)
                || !(sameSizes || (descriptor && zeroSizes))) {
            throw new InvalidZipException("local header differs");
        }
        return p + 30 + nameLen + extraLen;
    }

    /** 扩展字段按「id + 长度 + 内容」须恰好切完，且没有会改写条目的那几种（Office 的填充 0xA220 等放行）。 */
    private void extras(int from, int length) throws InvalidZipException {
        int p = from;
        int end = from + length;
        while (p < end) {
            need(p, 4, end);
            int id = u16(p);
            int size = u16(p + 2);
            need(p + 4, size, end);
            if (FORBIDDEN_EXTRAS.contains(id)) {
                throw new InvalidZipException("extra field");
            }
            p += 4 + size;
        }
    }

    /** 数据描述符（签名可有可无）须与中央目录一致；返回它的终点。 */
    private int descriptor(Entry e, int p) throws InvalidZipException {
        need(p, 12, b.length);
        int q = u32(p) == DESCRIPTOR ? p + 4 : p;
        need(q, 12, b.length);
        if (u32(q) != e.crc() || u32(q + 4) != e.packed() || u32(q + 8) != e.size()) {
            throw new InvalidZipException("descriptor");
        }
        return q + 12;
    }

    private long unpack(Entry e, int data, long budget, ByteArrayOutputStream out, int maxWanted)
            throws InvalidZipException {
        CRC32 crc = new CRC32();
        long total = 0;
        if (e.method() == 0) {
            if (e.packed() != e.size() || e.size() > budget) {
                throw new InvalidZipException("stored size");
            }
            crc.update(b, data, (int) e.packed());
            total = e.packed();
            write(out, b, data, (int) e.packed(), maxWanted);
        } else {
            Inflater inflater = new Inflater(true);
            try {
                inflater.setInput(b, data, (int) e.packed());
                byte[] buf = new byte[16 * 1024];
                while (!inflater.finished()) {
                    int n = inflater.inflate(buf);
                    if (n == 0 && !inflater.finished()) {
                        throw new InvalidZipException("truncated");
                    }
                    total += n;
                    if (total > budget || total > e.size()) {
                        throw new InvalidZipException("inflates too much");
                    }
                    crc.update(buf, 0, n);
                    write(out, buf, 0, n, maxWanted);
                }
                if (inflater.getBytesRead() != e.packed() || total != e.size()) {
                    throw new InvalidZipException("size differs");
                }
            } catch (DataFormatException ex) {
                throw new InvalidZipException("deflate");
            } finally {
                inflater.end();
            }
        }
        if (crc.getValue() != e.crc()) {
            throw new InvalidZipException("crc");
        }
        return total;
    }

    private static void write(ByteArrayOutputStream out, byte[] buf, int from, int n, int max)
            throws InvalidZipException {
        if (out == null) {
            return;
        }
        if (out.size() + n > max) {
            throw new InvalidZipException("wanted entry too large");
        }
        out.write(buf, from, n);
    }

    private static void need(int p, int n, int limit) throws InvalidZipException {
        if (p < 0 || n < 0 || (long) p + n > limit) {
            throw new InvalidZipException("truncated");
        }
    }

    private int u16(int p) {
        return (b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8;
    }

    private long u32(int p) {
        return (u16(p) | (long) u16(p + 2) << 16) & 0xFFFFFFFFL;
    }
}
