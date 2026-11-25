#!/usr/bin/env python3
"""生成报价 PDF 的内嵌字体 modules/b2b/src/main/resources/fonts/NotoSansSC-Regular-subset.ttf。

来源：Google Fonts 官方仓库的 Noto Sans SC 可变字体（SIL OFL 1.1，许可证文本 fonts/OFL-NotoSansSC.txt）
  https://raw.githubusercontent.com/google/fonts/2894aab31764f10f29c421bdfd2340d3b382d384/ofl/notosanssc/NotoSansSC%5Bwght%5D.ttf
  sha256 a3041811a78c361b1de50f953c805e0244951c21c5bd412f7232ef0d899af0da
做法：实例化 wght=400，子集到 GB2312 + Latin-1 + Latin Extended-A + 常用标点与货币，保留 glyf 轮廓（PDFBox 要 TTF）。
不在子集里的字符由 QuoteFont 换成 □（U+25A1，在 GB2312 里）。

用法（字体下载到单独的空目录）：
  python3 -m venv venv && venv/bin/pip install fonttools==4.60.2
  venv/bin/python -I scripts/b2b/make_quote_font.py <可变字体.ttf> <输出.ttf>
"""
import sys

from fontTools.subset import Options, Subsetter
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont


def gb2312():
    out = set()
    for hi in range(0xA1, 0xF8):
        for lo in range(0xA1, 0xFF):
            try:
                out.add(ord(bytes([hi, lo]).decode("gb2312")))
            except UnicodeDecodeError:
                pass
    return out


def wanted():
    cps = gb2312()
    cps |= set(range(0x20, 0x7F)) | set(range(0xA0, 0x180))
    cps |= set(range(0x2010, 0x2028)) | set(range(0x2030, 0x205F))  # 常用标点
    cps |= set(range(0x20A0, 0x20C0))  # 货币
    cps |= {0x2103, 0x2116, 0x2122, 0x2260, 0x2264, 0x2265, 0x25A1, 0xFFE5}
    cps |= set(range(0xFF01, 0xFF5F))  # 全角
    return cps


def main(src, dst):
    font = TTFont(src)
    if "glyf" not in font:
        sys.exit("源字体没有 glyf 轮廓（CFF 不能用）")
    font = instantiateVariableFont(font, {"wght": 400})
    opts = Options()
    opts.layout_features = []
    opts.hinting = False
    opts.notdef_outline = True
    opts.name_IDs = [0, 1, 2, 3, 4, 5, 6, 13, 14]
    opts.drop_tables += ["GSUB", "GPOS", "GDEF", "BASE", "vhea", "vmtx", "VORG", "STAT", "DSIG", "MVAR", "HVAR", "VVAR"]
    sub = Subsetter(opts)
    sub.populate(unicodes=wanted())
    sub.subset(font)
    cmap = font.getBestCmap()
    for must in (0x25A1, ord("报"), ord("A"), 0xFFE5):
        if must not in cmap:
            sys.exit("缺字形 U+%04X" % must)
    font.save(dst)
    print(dst, "codepoints", len(cmap), "glyphs", font["maxp"].numGlyphs)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
