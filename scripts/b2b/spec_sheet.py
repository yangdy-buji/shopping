"""供货商规格表（xlsx）的只读解析：每一行的单元格取值与该行的图片（b2b-#44，导入脚本 import_spec_sheet.py 用）。只用标准库。

表的版式（中英双语表头的“产品规格表”）：前几行是表头说明（交货条件、币种），第一行表头含 “Item name品名”，下一行是子表头。
各表的列不完全一样（有的多一列 “Item No货号”），所以按表头文字定位列，不写死列号。

图片两种来源：
- 浮动图（drawing）：锚点经常落在上一行，按“与哪一行纵向重叠最多”归属（用行高换算 EMU）。
- WPS 单元格图片（cellimages.xml）：单元格写的是 =DISPIMG("ID_…")，按 ID 找图。
"""
from __future__ import annotations

import hashlib
import posixpath
import re
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass, field

M = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"
R = "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}"
PR = "{http://schemas.openxmlformats.org/package/2006/relationships}"
XDR = "{http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing}"
A = "{http://schemas.openxmlformats.org/drawingml/2006/main}"
EMU_PER_POINT = 12700

# 表头关键字 → 字段名。区块（产品 / 中包 / 外箱）里的同名子表头（长、高、宽、毛重、条码、包装类型）按出现顺序区分。
HEADER_ITEM_NAME = "Item name"
TOP_HEADERS = {
    "Item name": "name",
    "Item description": "description",
    "Ingredients": "ingredients",
    "Item No": "itemNo",
    "PHOTO": "photo",
    "Price EXW": "price",
    "MOQ": "moq",
    "SHELF LIFE": "shelfLife",
    "Period of production": "productionPeriod",
}
# 子表头（在 “Item name” 的下一行）；区块按顶层表头 Item details / Block details / Shipping carton details / Layer / Pallet
BLOCKS = {"Item details": "item", "Block details": "inner", "Shipping carton details": "carton", "Layer": "layer", "Pallet": "pallet"}
SUB_HEADERS = [
    ("Width", "width"),
    ("Height", "height"),
    ("Depth", "depth"),
    ("Density", "density"),
    ("Net weight", "netWeight"),
    ("Volume", "volume"),
    ("Barcode", "barcode"),
    ("Type of package", "packageType"),
    ("Quantity", "qty"),
    ("Gross weight", "grossWeight"),
]


@dataclass
class SheetImage:
    name: str          # 包内文件名，如 image12.png
    data: bytes
    sha256: str


@dataclass
class SheetRow:
    sheet: str
    row: int
    values: dict[str, str]                       # 字段 → 原始文本（去首尾空白；空格与 “/” 视为空）
    images: list[SheetImage] = field(default_factory=list)


@dataclass
class Sheet:
    name: str
    terms: str          # 交货条件（表头 “Terms of delivery …：EXW”）
    currency: str       # 币种（表头 “Currency …：USD”）
    columns: dict[str, str]   # 字段 → 列字母
    rows: list[SheetRow]


def col_index(letters: str) -> int:
    n = 0
    for ch in letters:
        n = n * 26 + ord(ch) - 64
    return n


def split_ref(ref: str) -> tuple[str, int]:
    m = re.fullmatch(r"([A-Z]+)(\d+)", ref)
    if not m:
        raise ValueError(f"bad cell ref {ref}")
    return m.group(1), int(m.group(2))


def blank(v: str | None) -> bool:
    return v is None or v.strip() in ("", "/")


class Workbook:
    def __init__(self, path: str):
        self.z = zipfile.ZipFile(path)
        self.shared = self._shared_strings()
        self.sheets = self._sheet_paths()
        self.cell_images = self._cell_images()

    def close(self) -> None:
        self.z.close()

    # ------------------------------------------------------------ 包结构

    def _xml(self, path: str) -> ET.Element:
        return ET.fromstring(self.z.read(path))

    def _rels(self, path: str) -> dict[str, str]:
        """部件的关系：Id → 包内绝对路径。"""
        d, b = posixpath.split(path)
        rp = posixpath.join(d, "_rels", b + ".rels")
        if rp not in self.z.namelist():
            return {}
        out = {}
        for e in self._xml(rp).iter(PR + "Relationship"):
            t = e.get("Target")
            out[e.get("Id")] = t.lstrip("/") if t.startswith("/") else posixpath.normpath(posixpath.join(d, t))
        return out

    def _shared_strings(self) -> list[str]:
        if "xl/sharedStrings.xml" not in self.z.namelist():
            return []
        return ["".join(t.text or "" for t in si.iter(M + "t")) for si in self._xml("xl/sharedStrings.xml").iter(M + "si")]

    def _sheet_paths(self) -> dict[str, str]:
        wb = self._xml("xl/workbook.xml")
        rels = self._rels("xl/workbook.xml")
        return {s.get("name"): rels[s.get(R + "id")] for s in wb.iter(M + "sheet")}

    def _cell_images(self) -> dict[str, str]:
        """WPS 单元格图片：ID_… → 包内图片路径。"""
        p = "xl/cellimages.xml"
        if p not in self.z.namelist():
            return {}
        rels = self._rels(p)
        out = {}
        for pic in self._xml(p).iter(XDR + "pic"):
            nv = pic.find(f"{XDR}nvPicPr/{XDR}cNvPr")
            blip = pic.find(f".//{A}blip")
            if nv is not None and blip is not None:
                out[nv.get("name")] = rels[blip.get(R + "embed")]
        return out

    def image(self, path: str) -> SheetImage:
        data = self.z.read(path)
        return SheetImage(posixpath.basename(path), data, hashlib.sha256(data).hexdigest())

    # ------------------------------------------------------------ 单元格

    def cells(self, sheet: str) -> tuple[dict[tuple[str, int], str], ET.Element]:
        root = self._xml(self.sheets[sheet])
        out: dict[tuple[str, int], str] = {}
        for c in root.iter(M + "c"):
            ref = c.get("r")
            t = c.get("t")
            f = c.find(M + "f")
            v = c.find(M + "v")
            if t == "s" and v is not None:
                text = self.shared[int(v.text)]
            elif t == "inlineStr":
                text = "".join(x.text or "" for x in c.iter(M + "t"))
            else:
                text = v.text if v is not None and v.text is not None else ""
            # WPS 单元格图片的公式留着，供按 ID 找图
            if f is not None and f.text and "DISPIMG" in f.text:
                text = f.text
            out[split_ref(ref)] = text
        return out, root

    def row_tops(self, root: ET.Element, count: int = 400) -> list[int]:
        """tops[i] = 第 i 行（从 0 起，即 Excel 的第 i+1 行）的上沿，EMU。"""
        fmt = root.find(M + "sheetFormatPr")
        dflt = float(fmt.get("defaultRowHeight", "15")) if fmt is not None else 15.0
        h = {int(r.get("r")): float(r.get("ht")) for r in root.iter(M + "row") if r.get("ht")}
        tops = [0]
        for i in range(1, count + 1):
            tops.append(tops[-1] + int(h.get(i, dflt) * EMU_PER_POINT))
        return tops

    def floating_images(self, sheet: str, root: ET.Element) -> dict[int, list[str]]:
        """浮动图 → 行号（Excel 行号，从 1 起），按与哪一行纵向重叠最多。"""
        sp = self.sheets[sheet]
        rels = self._rels(sp)
        drawing = root.find(M + "drawing")
        if drawing is None:
            return {}
        dp = rels[drawing.get(R + "id")]
        drels = self._rels(dp)
        tops = self.row_tops(root)
        out: dict[int, list[str]] = {}
        for anc in self._xml(dp):
            fr, to = anc.find(XDR + "from"), anc.find(XDR + "to")
            blip = anc.find(f".//{A}blip")
            if fr is None or to is None or blip is None:
                continue
            y0 = tops[int(fr.find(XDR + "row").text)] + int(fr.find(XDR + "rowOff").text)
            y1 = tops[int(to.find(XDR + "row").text)] + int(to.find(XDR + "rowOff").text)
            # 第 r 行（Excel 行号）占 [tops[r-1], tops[r])
            best = max(range(1, len(tops)), key=lambda r: max(0, min(y1, tops[r]) - max(y0, tops[r - 1])))
            out.setdefault(best, []).append(drels[blip.get(R + "embed")])
        return out


def _find_header_row(cells: dict[tuple[str, int], str]) -> int:
    for (col, row), v in sorted(cells.items(), key=lambda kv: (kv[0][1], col_index(kv[0][0]))):
        if col == "A" and v.strip().startswith(HEADER_ITEM_NAME):
            return row
    raise ValueError("找不到表头（Item name品名）")


def _columns(cells: dict[tuple[str, int], str], hdr: int) -> dict[str, str]:
    top = sorted(((c, v) for (c, r), v in cells.items() if r == hdr and v.strip()), key=lambda cv: col_index(cv[0]))
    sub = sorted(((c, v) for (c, r), v in cells.items() if r == hdr + 1 and v.strip()), key=lambda cv: col_index(cv[0]))
    cols: dict[str, str] = {}
    starts: list[tuple[int, str]] = []
    for c, v in top:
        for key, name in TOP_HEADERS.items():
            if v.strip().startswith(key) and name not in cols:
                cols[name] = c
        for key, block in BLOCKS.items():
            if v.strip().startswith(key):
                starts.append((col_index(c), block))
    starts.sort()
    for c, v in sub:
        ci = col_index(c)
        block = next((b for s, b in reversed(starts) if s <= ci), None)
        if block is None:
            continue
        for key, name in SUB_HEADERS:
            if v.strip().startswith(key):
                cols.setdefault(f"{block}.{name}", c)
                break
    return cols


def _header_value(cells: dict[tuple[str, int], str], hdr: int, prefix: str) -> str:
    for (c, r), v in cells.items():
        if r < hdr and c == "A" and v.strip().startswith(prefix):
            m = re.search(r"[:：]\s*(\S+)\s*$", v)
            return m.group(1) if m else ""
    return ""


def read(path: str) -> list[Sheet]:
    """读整个规格表：每个工作表的表头信息与数据行（品名为空的行跳过）。"""
    wb = Workbook(path)
    try:
        out = []
        for name in wb.sheets:
            cells, root = wb.cells(name)
            try:
                hdr = _find_header_row(cells)
            except ValueError:
                continue
            cols = _columns(cells, hdr)
            floating = wb.floating_images(name, root)
            rows = []
            last = max(r for _, r in cells)
            for r in range(hdr + 2, last + 1):
                raw_name = cells.get(("A", r), "")
                if blank(raw_name):
                    continue
                values = {}
                for fname, c in cols.items():
                    v = cells.get((c, r), "")
                    if fname == "photo":
                        continue
                    values[fname] = "" if blank(v) else v.strip()
                imgs = [wb.image(p) for p in floating.get(r, [])]
                photo = cells.get((cols.get("photo", ""), r), "")
                for m in re.finditer(r'ID_[0-9A-F]+', photo):
                    p = wb.cell_images.get(m.group(0))
                    if p:
                        imgs.append(wb.image(p))
                rows.append(SheetRow(name, r, values, imgs))
            out.append(Sheet(name, _header_value(cells, hdr, "Terms of delivery"), _header_value(cells, hdr, "Currency"), cols, rows))
        return out
    finally:
        wb.close()


# ------------------------------------------------------------------ 取值的规范化


def ean_ok(code: str) -> bool:
    """EAN-13 / UPC-A / EAN-8 / ITF-14 的校验位。"""
    if not re.fullmatch(r"\d{8}|\d{12,14}", code or ""):
        return False
    digits = [int(d) for d in code]
    body, check = digits[:-1], digits[-1]
    total = sum(d * (3 if i % 2 == 0 else 1) for i, d in enumerate(reversed(body)))
    return (10 - total % 10) % 10 == check


def number(text: str) -> str | None:
    """“0.0028 kg”“2.8g”“5K” → 数字文本；取不到为 None。"""
    m = re.search(r"\d+(?:\.\d+)?", (text or "").replace(",", ""))
    return m.group(0) if m else None


def moq_qty(text: str) -> int | None:
    m = re.fullmatch(r"\s*(\d+(?:\.\d+)?)\s*([kK万]?)\s*(?:pcs)?\s*", text or "")
    if not m:
        return None
    n = float(m.group(1)) * (1000 if m.group(2) in ("k", "K") else 10000 if m.group(2) == "万" else 1)
    return int(n)
