#!/usr/bin/env python3
"""scripts/b2b/spec_sheet.py 与 import_spec_sheet.py 的自测（b2b-#44）：用现造的小 xlsx 验证
表头定位与区块列、浮动图按纵向重叠归属到行、WPS 单元格图片、商品 key（有效 EAN-13 / 表名-行号）、
清单与规格表对不上时拒绝（漏行、重复行、图片不在那一行、中文成分没有 INCI）、底价只进内部贸易信息、
预演不上传不带幂等键、真跑按类型上传并带幂等键、--publish 只发布这次的系列、凭据不出现在输出里。"""
from __future__ import annotations

import base64
import contextlib
import copy
import io
import json
import pathlib
import shutil
import struct
import sys
import tempfile
import threading
import unittest
import zipfile
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

ROOT = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT / "b2b"))
import import_spec_sheet as iss  # noqa: E402
import spec_sheet  # noqa: E402

PASSWORD = "Sup3r-Secret-Pw"
TOTP_SECRET = base64.b32encode(b"1234567890" * 2).decode()
EMAIL = "importer@example.test"
SHEET = "Brand A"
ROW_HT = 30  # 磅


def png(rgb: tuple[int, int, int], w: int = 4, h: int = 3) -> bytes:
    def chunk(t: bytes, d: bytes) -> bytes:
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    raw = b"".join(b"\x00" + bytes(rgb) * w for _ in range(h))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def esc(s: str) -> str:
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


def cell(ref: str, text: str) -> str:
    if text.startswith("="):
        return f'<c r="{ref}" t="str"><f>{esc(text[1:])}</f><v>#NAME?</v></c>'
    return f'<c r="{ref}" t="inlineStr"><is><t>{esc(text)}</t></is></c>'


HEADER = {"A": "Item name品名", "B": "Item description 项目描述", "C": "Ingredients成分", "D": "PHOTO图片",
          "E": "Price EXW价格（USD)", "F": "MOQ起订量", "G": "Item details产品信息", "O": "Block details 中包信息",
          "V": "Shipping carton details外箱信息", "AD": "SHELF LIFE保质期"}
SUB = {"G": "Width, cm长", "H": "Height, cm高", "I": "Depth, cm宽", "J": "Density (if any)", "K": "Net weight in Kilo",
       "L": "Volume, ml", "M": "Barcode EAN13", "N": "Type of package", "O": "Quantity per block", "P": "Barcode ITF-14",
       "Q": "Gross weight毛重", "R": "Type of package", "S": "Width, cm", "T": "Height, cm", "U": "Depth, cm",
       "V": "Quantity per shipping carton", "W": "Barcode ITF-14", "X": "Gross weight in Kilo", "Y": "Width, cm",
       "Z": "Height, cm", "AA": "Depth, cm"}


def data_row(name, desc, ingredients, price, barcode, volume, photo=""):
    return {"A": name, "B": desc, "C": ingredients, "D": photo, "E": price, "F": "5K", "G": "14.1", "H": "8.1",
            "I": "3", "K": "0.0028 kg", "L": volume, "M": barcode, "N": "塑胶外壳", "O": "24", "P": "19421908526023",
            "Q": "0.84", "R": "纸箱", "S": "28.8", "T": "20.8", "U": "14.8", "V": "192", "W": "29421908526020",
            "X": "8", "Y": "59.6", "Z": "43.6", "AA": "32.6", "AD": "3 YEARS"}


ROWS = {
    1: {"A": "Terms of delivery (FOB/FCA)：EXW"},
    2: {"A": "Currency (EURO or USD)：USD"},
    4: HEADER,
    5: SUB,
    6: data_row("Lip Balm-Honey\n润唇棒-蜂蜜", "滋润", "INGREDIENTS：BEESWAX、SQUALANE", "1.37", "9421908526026", "2.8g"),
    7: data_row("Lip Balm-Grape\n润唇棒-葡萄", "滋润", "INGREDIENTS：BEESWAX、PARFUM", "1.37", "695820301665", "2.8g"),
    8: data_row("Hand Cream\n护手霜", "护手", "成分：水*、甘油、1,3-丙二醇*、香精 其他微量成分：柠檬酸* 注：* 表示天然来源成分",
                "2.07", "", "75g", photo='=_xlfn.DISPIMG("ID_0A1B2C3D",1)'),
}


def anchor(r_from: int, off_from: int, r_to: int, off_to: int, rid: str) -> str:
    return (f'<xdr:twoCellAnchor><xdr:from><xdr:col>3</xdr:col><xdr:colOff>0</xdr:colOff><xdr:row>{r_from}</xdr:row>'
            f'<xdr:rowOff>{off_from}</xdr:rowOff></xdr:from><xdr:to><xdr:col>4</xdr:col><xdr:colOff>0</xdr:colOff>'
            f'<xdr:row>{r_to}</xdr:row><xdr:rowOff>{off_to}</xdr:rowOff></xdr:to><xdr:pic><xdr:blipFill>'
            f'<a:blip r:embed="{rid}"/></xdr:blipFill></xdr:pic><xdr:clientData/></xdr:twoCellAnchor>')


def make_xlsx(path: pathlib.Path, rows: dict = ROWS) -> None:
    ns = ('xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" '
          'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"')
    rel_ns = 'xmlns="http://schemas.openxmlformats.org/package/2006/relationships"'
    sheet_rows = "".join(
        f'<row r="{r}"' + (f' ht="{ROW_HT}" customHeight="1"' if r >= 6 else "") + ">"
        + "".join(cell(f"{c}{r}", v) for c, v in cols.items() if v) + "</row>"
        for r, cols in sorted(rows.items()))
    emu = ROW_HT * 12700
    # 图 1 的锚点从第 5 行（0 起为 4）快到底处开始，主要落在第 6 行；图 2 规整地在第 7 行
    drawing = ('<xdr:wsDr xmlns:xdr="http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing" '
               'xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" '
               'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">'
               + anchor(4, 15 * 12700 - 20000, 5, int(emu * 0.9), "rId1")
               + anchor(6, 1000, 6, emu - 1000, "rId2") + "</xdr:wsDr>")
    cellimages = ('<etc:cellImages xmlns:etc="http://www.wps.cn/officeDocument/2017/etCustomData" '
                  'xmlns:xdr="http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing" '
                  'xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" '
                  'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">'
                  '<etc:cellImage><xdr:pic><xdr:nvPicPr><xdr:cNvPr id="1" name="ID_0A1B2C3D"/></xdr:nvPicPr>'
                  '<xdr:blipFill><a:blip r:embed="rId1"/></xdr:blipFill></xdr:pic></etc:cellImage></etc:cellImages>')
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("xl/workbook.xml", f'<workbook {ns}><sheets><sheet name="{SHEET}" sheetId="1" r:id="rId1"/>'
                                      '</sheets></workbook>')
        z.writestr("xl/_rels/workbook.xml.rels", f'<Relationships {rel_ns}><Relationship Id="rId1" '
                                                 'Target="worksheets/sheet1.xml"/></Relationships>')
        z.writestr("xl/worksheets/sheet1.xml", f'<worksheet {ns}><sheetFormatPr defaultRowHeight="15"/>'
                                               f'<sheetData>{sheet_rows}</sheetData><drawing r:id="rId1"/></worksheet>')
        z.writestr("xl/worksheets/_rels/sheet1.xml.rels", f'<Relationships {rel_ns}><Relationship Id="rId1" '
                                                          'Target="../drawings/drawing1.xml"/></Relationships>')
        z.writestr("xl/drawings/drawing1.xml", drawing)
        z.writestr("xl/drawings/_rels/drawing1.xml.rels",
                   f'<Relationships {rel_ns}><Relationship Id="rId1" Target="../media/image1.png"/>'
                   '<Relationship Id="rId2" Target="../media/image2.png"/></Relationships>')
        z.writestr("xl/cellimages.xml", cellimages)
        z.writestr("xl/_rels/cellimages.xml.rels", f'<Relationships {rel_ns}><Relationship Id="rId1" '
                                                   'Target="media/image3.png"/></Relationships>')
        z.writestr("xl/media/image1.png", png((200, 10, 10)))
        z.writestr("xl/media/image2.png", png((10, 200, 10)))
        z.writestr("xl/media/image3.png", png((10, 10, 200)))


def manifest() -> dict:
    img = lambda row, name: {"sheet": SHEET, "row": row, "image": name}  # noqa: E731
    return {
        "workbook": "sheet.xlsx",
        "cutDir": "cut",
        "category": {"slug": "cosmetics", "sort": 6, "backendCategoryName": "化妆品", "name": {"en": "Cosmetics", "zh": "化妆品"},
                     "intro": {"en": "Intro", "zh": "简介"}, "cover": img(6, "image1.png"),
                     "coverAlt": {"en": "Cover", "zh": "封面"}},
        "brands": {"A": {"en": "Brand A", "zh": "品牌甲"}},
        "common": {"moq": {"en": "5,000 pcs", "zh": "5000 件"}, "sample": {"en": "Samples", "zh": "样品"}},
        "inciZh": {"水": "Aqua (Water)", "甘油": "Glycerin", "1,3-丙二醇": "Propanediol", "香精": "Fragrance (Parfum)",
                   "柠檬酸": "Citric Acid"},
        "series": [
            {"ref": "T-01", "slug": "brand-a-lip-balm", "sort": 1, "brand": "A", "family": "Brand A Lip Balm",
             "title": {"en": "Brand A Lip Balm", "zh": "品牌甲润唇棒"}, "short": {"en": "Short", "zh": "简述"},
             "description": {"en": "Long", "zh": "详情"}, "media": [img(6, "image1.png"), img(7, "image2.png")],
             "detail": {"dir": "lip", "skip": ["blank.png"]},
             "variants": [{"sheet": SHEET, "row": 6, "name": {"en": "Honey", "zh": "蜂蜜"}, "image": img(6, "image1.png")},
                          {"sheet": SHEET, "row": 7, "name": {"en": "Grape", "zh": "葡萄"}, "image": img(7, "image2.png")}]},
            {"ref": "T-02", "slug": "brand-a-hand-cream", "sort": 2, "brand": "A", "family": "Brand A Hand Cream",
             "title": {"en": "Brand A Hand Cream", "zh": "品牌甲护手霜"}, "short": {"en": "Short", "zh": "简述"},
             "description": {"en": "Long", "zh": "详情"}, "media": [img(8, "image3.png")],
             "variants": [{"sheet": SHEET, "row": 8, "name": {"en": "75 g", "zh": "75 克"}, "image": img(8, "image3.png")}]},
        ],
    }


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp)
        make_xlsx(self.tmp / "sheet.xlsx")
        (self.tmp / "cut" / "lip").mkdir(parents=True)
        (self.tmp / "cut" / "lip" / "d_01.png").write_bytes(png((1, 2, 3), 8, 20))
        (self.tmp / "cut" / "lip" / "d_02.png").write_bytes(png((4, 5, 6), 8, 20))
        (self.tmp / "cut" / "lip" / "blank.png").write_bytes(png((255, 255, 255), 8, 20))
        self.manifest_path = self.tmp / "manifest.json"
        self.write_manifest(manifest())

    def write_manifest(self, m: dict) -> None:
        self.manifest_path.write_text(json.dumps(m, ensure_ascii=False))

    def build(self, m: dict | None = None) -> iss.Built:
        work = self.tmp / "work"
        work.mkdir(exist_ok=True)
        return iss.build(m or manifest(), spec_sheet.read(str(self.tmp / "sheet.xlsx")), self.tmp / "cut", work)


class ReadTest(Base):
    def test_header_blocks_terms_and_images(self):
        [sh] = spec_sheet.read(str(self.tmp / "sheet.xlsx"))
        self.assertEqual((sh.name, sh.terms, sh.currency), (SHEET, "EXW", "USD"))
        self.assertEqual(sh.columns["item.barcode"], "M")
        self.assertEqual(sh.columns["inner.qty"], "O")
        self.assertEqual(sh.columns["inner.barcode"], "P")
        self.assertEqual(sh.columns["carton.qty"], "V")
        self.assertEqual(sh.columns["carton.grossWeight"], "X")
        rows = {r.row: r for r in sh.rows}
        self.assertEqual(sorted(rows), [6, 7, 8])
        # 锚点起在第 5 行的图按重叠归到第 6 行；WPS 单元格图片按 ID 找到
        self.assertEqual([i.name for i in rows[6].images], ["image1.png"])
        self.assertEqual([i.name for i in rows[7].images], ["image2.png"])
        self.assertEqual([i.name for i in rows[8].images], ["image3.png"])
        self.assertEqual(rows[6].values["price"], "1.37")
        self.assertEqual(rows[8].values["item.barcode"], "")

    def test_ean_and_moq(self):
        self.assertTrue(spec_sheet.ean_ok("9421908526026"))
        self.assertFalse(spec_sheet.ean_ok("9421908526027"))
        self.assertEqual(spec_sheet.moq_qty("5K"), 5000)
        self.assertEqual(spec_sheet.moq_qty("1万"), 10000)
        self.assertIsNone(spec_sheet.moq_qty("/"))


class BuildTest(Base):
    def test_products_keys_trade_and_content(self):
        b = self.build()
        lip, hand = b.request["listings"]
        keys = [p["key"] for p in lip["products"]]
        self.assertEqual(keys, ["9421908526026", "branda-7"])  # 12 位条码无效：不作 GTIN，用 表名-行号
        self.assertEqual([p["gtin"] for p in lip["products"]], ["9421908526026", None])
        self.assertTrue(any("695820301665" in n for n in b.notes))
        t = lip["products"][0]["trade"]
        self.assertEqual((t["floorPrice"], t["currency"], t["incoterm"], t["moqQty"], t["sourceRef"]),
                         (1.37, "USD", "EXW", 5000, f"{SHEET}!R6"))
        self.assertEqual(t["raw"]["inner.barcode"], "19421908526023")
        self.assertNotIn("price", t["raw"])
        # 价格只在内部贸易信息里：展示内容、图片、类目里都没有
        public = json.dumps({k: v for k, v in lip.items() if k != "products"}, ensure_ascii=False)
        public += json.dumps(b.request["category"], ensure_ascii=False)
        public += json.dumps([{k: v for k, v in p.items() if k != "trade"} for p in lip["products"]])
        self.assertNotIn("1.37", public)
        self.assertNotIn("EXW", public)
        self.assertNotIn("19421908526023", public)  # ITF-14 只存内部
        c = lip["content"]
        self.assertEqual(c["moqQty"], 5000)
        self.assertIn("24 pcs per inner box (28.8 × 20.8 × 14.8 cm, 0.84 kg)", c["packaging"]["en"])
        self.assertIn("外箱 192 件（59.6 × 43.6 × 32.6 cm, 8 kg）", c["packaging"]["zh"])
        specs = {s["name"]["en"]: s["value"] for s in c["specs"]}
        self.assertEqual(specs["Net content"]["en"], "2.8 g (0.10 oz)")
        self.assertEqual(specs["Unit packaging"]["zh"], "塑料")
        self.assertEqual(specs["Barcode"]["en"], "EAN-13 on most variants")
        # 两款成分不同：按款式分组列出
        self.assertIn("Honey:\nBEESWAX, SQUALANE", c["ingredients"]["en"])
        self.assertIn("葡萄：\nBEESWAX, PARFUM", c["ingredients"]["zh"])
        # 展示图去重、详情图跳过清单里的空白图
        self.assertEqual(len(lip["media"]), 2)
        self.assertEqual(len(lip["detailImages"]), 2)
        self.assertEqual(lip["products"][0]["netUnit"], "OZ")
        self.assertEqual(hand["products"][0]["weightLb"], 0.006)

    def test_chinese_ingredients_translated_to_inci(self):
        hand = self.build().request["listings"][1]["content"]["ingredients"]
        self.assertEqual(hand["en"], "Aqua (Water)*, Glycerin, Propanediol*, Fragrance (Parfum)\n"
                                     "Other minor ingredients: Citric Acid*\n* Naturally derived ingredient.")
        self.assertEqual(hand["zh"], "水*、甘油、1,3-丙二醇*、香精\n其他微量成分：柠檬酸*\n注：* 表示天然来源成分")

    def test_unknown_chinese_ingredient_rejected(self):
        m = manifest()
        del m["inciZh"]["甘油"]
        with self.assertRaisesRegex(iss.ManifestError, "甘油"):
            self.build(m)

    def test_every_row_must_be_used_once(self):
        m = manifest()
        m["series"][1]["variants"] = []
        m["series"].pop()
        with self.assertRaisesRegex(iss.ManifestError, "第 8 行"):
            self.build(m)
        m = manifest()
        m["series"][1]["variants"][0]["row"] = 7
        with self.assertRaisesRegex(iss.ManifestError, "已被 T-01 用过"):
            self.build(m)

    def test_image_must_belong_to_row(self):
        m = manifest()
        m["series"][0]["variants"][1]["image"] = {"sheet": SHEET, "row": 7, "image": "image1.png"}
        with self.assertRaisesRegex(iss.ManifestError, "image1.png"):
            self.build(m)

    @unittest.skipUnless(shutil.which("sips"), "裁图需要 macOS 的 sips")
    def test_crop_from_left_edge(self):
        src = self.tmp / "wide.png"
        src.write_bytes(png((1, 1, 1), 300, 40))
        out = iss.crop(src, (0, 120), self.tmp / "c.png")
        (self.tmp / "c2.png").write_bytes(out)
        self.assertEqual(iss.image_size(self.tmp / "c2.png"), (119, 40))


try:
    from PIL import Image
except ImportError:  # 门禁机器没有 Pillow 时跳过画布测试
    Image = None


def pil_png(size: tuple[int, int], box: tuple[int, int, int, int] | None, rgb=(200, 30, 30), alpha=False) -> bytes:
    """白底（或透明底）上一块纯色；box 为空 = 整张都是纯色。"""
    im = Image.new("RGBA", size, (0, 0, 0, 0) if alpha else (255, 255, 255, 255))
    im.paste((*rgb, 255), box or (0, 0, *size))
    buf = io.BytesIO()
    im.save(buf, "PNG")
    return buf.getvalue()


def bbox(data: bytes, rgb) -> tuple[int, int, int, int]:
    im = Image.open(io.BytesIO(data)).convert("RGB")
    near = im.point(lambda v: v).split()
    mask = Image.merge("RGB", near).point(lambda v: v)  # 复制
    px = mask.load()
    xs, ys = [], []
    for y in range(0, mask.height, 2):
        for x in range(0, mask.width, 2):
            if all(abs(px[x, y][i] - rgb[i]) < 40 for i in range(3)):
                xs.append(x)
                ys.append(y)
    return min(xs), min(ys), max(xs), max(ys)


@unittest.skipUnless(Image, "统一画布需要 Pillow")
class CanvasTest(Base):
    def test_small_product_in_a_big_white_field_is_trimmed_centred_and_square(self):
        c = iss.Canvas(size=600, margin=0.1, max_upscale=3)
        out = c.compose([(pil_png((400, 300), (10, 20, 60, 120)), 1.0)])  # 50 × 100 的小块
        im = Image.open(io.BytesIO(out))
        self.assertEqual((im.size, im.format), ((600, 600), "JPEG"))
        self.assertEqual(im.convert("RGB").getpixel((3, 3)), (255, 255, 255))
        x0, y0, x1, y1 = bbox(out, (200, 30, 30))
        self.assertAlmostEqual(y1 - y0, 300, delta=6)  # 放大上限 3 倍：100 → 300
        self.assertAlmostEqual((x0 + x1) / 2, 300, delta=4)
        self.assertAlmostEqual((y0 + y1) / 2, 300, delta=4)

    def test_large_and_transparent_images_fill_the_same_inner_box(self):
        c = iss.Canvas(size=600, margin=0.1)
        for data in (pil_png((3000, 4000), (1000, 1000, 1500, 3000)), pil_png((900, 1800), (300, 200, 600, 1400), alpha=True)):
            x0, y0, x1, y1 = bbox(c.compose([(data, 1.0)]), (200, 30, 30))
            self.assertAlmostEqual(y1 - y0, 480, delta=6)  # 600 × (1 − 2 × 0.1)

    def test_lineup_is_bottom_aligned_with_relative_scale_and_picks_rows(self):
        c = iss.Canvas(size=600, margin=0.1)
        tall = pil_png((120, 320), (10, 10, 110, 310))
        short = pil_png((120, 320), (10, 10, 110, 310), rgb=(30, 30, 200))
        out = c.compose([(tall, 1.0), (short, 0.5)])
        a, b = bbox(out, (200, 30, 30)), bbox(out, (30, 30, 200))
        self.assertAlmostEqual(a[3], b[3], delta=3)  # 底部对齐
        self.assertAlmostEqual((b[3] - b[1]) / (a[3] - a[1]), 0.5, delta=0.03)
        self.assertLess(a[2], b[0])
        # 三个近方形：两行（2 + 1）比一行排得大
        sq = [(pil_png((300, 300), (10, 10, 290, 290), rgb=k), 1.0) for k in ((200, 30, 30), (30, 30, 200), (30, 160, 30))]
        out = c.compose(sq)
        r, g = bbox(out, (200, 30, 30)), bbox(out, (30, 160, 30))
        self.assertGreater(g[1], r[3])
        self.assertGreater(r[3] - r[1], 200)

    def test_image_with_its_own_background_gets_rounded_corners_on_white(self):
        c = iss.Canvas(size=600, margin=0.1)
        out = Image.open(io.BytesIO(c.compose([(pil_png((100, 300), None), 1.0)]))).convert("RGB")
        x0 = 300 - 80  # 160 × 480 的条，左上角在 (220, 60)
        self.assertGreater(min(out.getpixel((x0 + 1, 61))), 200)  # 圆角处露出白底
        self.assertLess(out.getpixel((300, 300))[1], 80)

    def test_build_with_canvas_puts_the_lineup_first_and_squares_every_display_image(self):
        m = manifest()
        m["canvas"] = {"size": 300}
        img = lambda row, name: {"sheet": SHEET, "row": row, "image": name}  # noqa: E731
        m["series"][0]["cover"] = {"images": [img(6, "image1.png"), dict(img(7, "image2.png"), scale=0.8)]}
        built = self.build(m)
        l = built.request["listings"][0]
        self.assertEqual(len(l["media"]), 3)
        shots = [built.images[x["sha256"]] for x in l["media"]] + [built.images[p["image"]["sha256"]] for p in l["products"]]
        for p in shots:
            self.assertEqual(p.ext, ".jpg")
            self.assertEqual(Image.open(io.BytesIO(p.data)).size, (300, 300))
        self.assertEqual(l["products"][0]["image"]["sha256"], l["media"][1]["sha256"])
        self.assertNotEqual(l["media"][0]["sha256"], l["media"][1]["sha256"])
        self.assertEqual(built.mapping[0]["main_sha256"], l["media"][0]["sha256"])
        # 详情长图与品类封面不过画布
        self.assertEqual(built.images[l["detailImages"][0]["sha256"]].ext, ".png")
        # 写出来给人看
        iss.write_images(self.tmp / "shots", built)
        self.assertEqual(sorted(f.name for f in (self.tmp / "shots").iterdir()),
                         ["T-01-m1.jpg", "T-01-m2.jpg", "T-01-m3.jpg", "T-01-v1.jpg", "T-01-v2.jpg", "T-02-m1.jpg", "T-02-v1.jpg"])

    def test_cover_without_canvas_is_rejected(self):
        m = manifest()
        m["series"][0]["cover"] = {"images": [{"sheet": SHEET, "row": 6, "image": "image1.png"}]}
        with self.assertRaisesRegex(iss.ManifestError, "canvas"):
            self.build(m)


class PackagingTest(Base):
    def rows(self, **second) -> dict:
        rows = copy.deepcopy(ROWS)
        rows[7].update(second)
        return rows

    def test_groups_with_different_packing_get_one_line_each(self):
        make_xlsx(self.tmp / "sheet.xlsx", self.rows(V="96"))
        pk = self.build().request["listings"][0]["content"]["packaging"]
        self.assertEqual(pk["zh"], ["蜂蜜：中包 24 件（28.8 × 20.8 × 14.8 cm, 0.84 kg）；外箱 192 件（59.6 × 43.6 × 32.6 cm, 8 kg）",
                                    "葡萄：中包 24 件（28.8 × 20.8 × 14.8 cm, 0.84 kg）；外箱 96 件（59.6 × 43.6 × 32.6 cm, 8 kg）"])
        self.assertEqual(len(pk["en"]), 2)
        self.assertTrue(pk["en"][0].startswith("Honey: 24 pcs per inner box") and "; 192 pcs per carton" in pk["en"][0])

    def test_same_packing_stays_two_plain_lines_and_a_too_long_line_is_not_merged(self):
        pk = self.build().request["listings"][0]["content"]["packaging"]
        self.assertEqual(pk["zh"], ["中包 24 件（28.8 × 20.8 × 14.8 cm, 0.84 kg）", "外箱 192 件（59.6 × 43.6 × 32.6 cm, 8 kg）"])
        make_xlsx(self.tmp / "sheet.xlsx", self.rows(V="96"))
        m = manifest()
        m["series"][0]["variants"][0]["name"] = {"en": "Honey " + "x" * 70, "zh": "蜂蜜"}
        pk = self.build(m).request["listings"][0]["content"]["packaging"]
        self.assertEqual((len(pk["en"]), len(pk["zh"])), (4, 4))


# ------------------------------------------------------------------ 对后台


class Fake:
    def __init__(self):
        self.calls: list[tuple[str, str, dict, bytes]] = []
        self.known: dict[str, str] = {}
        self.n = 0
        self.imports: list[tuple[dict, dict, dict]] = []
        self.drafts = [{"id": "5", "refNo": "T-01", "version": 1}, {"id": "6", "refNo": "OTHER", "version": 1}]
        outer = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, status, body=None, headers=None):
                data = json.dumps(body or {}).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                for k, v in (headers or {}).items():
                    self.send_header(k, v)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def _record(self):
                n = int(self.headers.get("Content-Length") or 0)
                data = self.rfile.read(n) if n else b""
                outer.calls.append((self.command, self.path, dict(self.headers), data))
                return urlparse(self.path), data

            def do_GET(self):
                u, _ = self._record()
                if u.path == "/api/admin/v1/session":
                    return self._send(200, {}, {"Set-Cookie": "XSRF-TOKEN=tok; Path=/"})
                if u.path == "/api/admin/v1/b2b/listings":
                    return self._send(200, {"items": outer.drafts, "total": len(outer.drafts)})
                return self._send(404)

            def do_PUT(self):
                self._record()
                return self._send(200)

            def do_POST(self):
                u, data = self._record()
                if u.path == "/api/admin/v1/auth/login":
                    return self._send(200, {})
                if u.path == "/api/admin/v1/b2b/import/images":
                    return self._send(200, {"keys": outer.known})
                if u.path == "/api/admin/v1/b2b/media/uploads":
                    outer.n += 1
                    body = json.loads(data)
                    host = self.headers["Host"]
                    return self._send(200, {"objectKey": f"product/b2b-import/{outer.n}.png",
                                            "putUrl": f"http://{host}/put/{outer.n}", "contentType": body["contentType"]})
                if u.path == "/api/admin/v1/b2b/import/spec-sheet":
                    q = {k: v[0] for k, v in parse_qs(u.query).items()}
                    outer.imports.append((json.loads(data), q, dict(self.headers)))
                    return self._send(200, {"listings": {"created": 2}, "productsCreated": 3, "trades": {"created": 3},
                                            "category": {"created": 1}, "todos": []})
                if u.path.endswith("/publish"):
                    return self._send(200, {})
                return self._send(404)

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.base = f"http://127.0.0.1:{self.server.server_address[1]}"

    def close(self):
        self.server.shutdown()
        self.server.server_close()


class HttpTest(Base):
    def setUp(self):
        super().setUp()
        self.fake = Fake()
        self.addCleanup(self.fake.close)
        self.env = {"B2B_IMPORT_BASE_URL": self.fake.base, "B2B_IMPORT_EMAIL": EMAIL,
                    "B2B_IMPORT_PASSWORD": PASSWORD, "B2B_IMPORT_TOTP_SECRET": TOTP_SECRET}

    def run_main(self, *args, env=None) -> tuple[int, str]:
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stderr(err):
            code = iss.main(["--specs-dir", str(self.tmp), "--manifest", str(self.manifest_path), *args],
                            env=self.env if env is None else env, out=out)
        return code, out.getvalue() + err.getvalue()

    def test_dry_run_uploads_nothing_and_sends_no_idempotency_key(self):
        code, text = self.run_main("--dry-run")
        self.assertEqual(code, 0, text)
        self.assertFalse(any(p.endswith("/media/uploads") for _, p, _, _ in self.fake.calls))
        body, q, headers = self.fake.imports[0]
        self.assertEqual(q, {"dryRun": "true", "overwriteManual": "false"})
        self.assertNotIn("Idempotency-Key", headers)
        self.assertTrue(body["listings"][0]["media"][0]["key"].startswith("product/b2b-import/dry-run/"))
        for secret in (PASSWORD, TOTP_SECRET, self.fake.base):
            self.assertNotIn(secret, text)

    def test_real_run_uploads_by_type_and_publishes_only_this_import(self):
        code, text = self.run_main("--publish")
        self.assertEqual(code, 0, text)
        ups = [json.loads(b) for m, p, _, b in self.fake.calls if p.endswith("/media/uploads")]
        self.assertEqual({u["contentType"] for u in ups}, {"image/png"})
        self.assertEqual(len(ups), 5)  # 3 张表内图 + 2 张详情图；类目封面与首图同一张，不重复传
        puts = [p for m, p, _, _ in self.fake.calls if m == "PUT"]
        self.assertEqual(len(puts), 5)
        body, q, headers = self.fake.imports[0]
        self.assertEqual(q["dryRun"], "false")
        self.assertTrue(headers.get("Idempotency-Key"))
        self.assertTrue(all(m["key"].startswith("product/b2b-import/") for m in body["listings"][0]["media"]))
        published = [p for m, p, _, _ in self.fake.calls if p.endswith("/publish")]
        self.assertEqual(published, ["/api/admin/v1/b2b/listings/5/publish"])

    def test_known_images_not_uploaded_again(self):
        b = self.build()
        self.fake.known = {h: f"product/b2b-import/old-{i}.png" for i, h in enumerate(sorted(b.images))}
        code, text = self.run_main()
        self.assertEqual(code, 0, text)
        self.assertFalse(any(p.endswith("/media/uploads") for _, p, _, _ in self.fake.calls))

    def test_check_mode_needs_no_backend(self):
        code, text = self.run_main("--check", env={})
        self.assertEqual(code, 0, text)
        self.assertIn("2 个系列，3 个款式", text)
        self.assertEqual(self.fake.calls, [])

    def test_manifest_mismatch_exits_2_before_login(self):
        m = manifest()
        m["series"][0]["variants"][0]["row"] = 99
        self.write_manifest(m)
        code, text = self.run_main()
        self.assertEqual(code, 2)
        self.assertIn("第 99 行", text)
        self.assertEqual(self.fake.calls, [])

    def test_missing_env_exits_2(self):
        env = copy.copy(self.env)
        del env["B2B_IMPORT_PASSWORD"]
        code, _ = self.run_main(env=env)
        self.assertEqual(code, 2)


if __name__ == "__main__":
    unittest.main()
