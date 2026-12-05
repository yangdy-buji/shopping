#!/usr/bin/env python3
"""B2B 化妆品规格表导入（变更 b2b-#44，方案 docs/plans/b2b-cosmetics-import.md）。

读供货商规格表（xlsx，scripts/b2b/spec_sheet.py 解析）、切图目录与清单 spec_sheet_cosmetics.json，
一个系列一个展示商品草稿、每行一个变体产品，底价与装箱原始数据进内部贸易信息（b2b_product_trade，不上站）。
经 POST /api/admin/v1/b2b/import/spec-sheet 提交；加 --publish 对导入的草稿逐个调普通发布接口。

    export B2B_IMPORT_BASE_URL=http://localhost:8001        # 管理后台地址
    export B2B_IMPORT_EMAIL=...  B2B_IMPORT_PASSWORD=...    # 须有 b2b:publish、b2b:listing 与 b2b:cost
    export B2B_IMPORT_TOTP_SECRET=...   # 或一次性验证码 B2B_IMPORT_TOTP
    scripts/b2b/import_spec_sheet.py --specs-dir ~/works/specs --dry-run    # 预演：不上传、不写库
    scripts/b2b/import_spec_sheet.py --specs-dir ~/works/specs              # 导入草稿
    scripts/b2b/import_spec_sheet.py --specs-dir ~/works/specs --publish    # 导入并发布
    scripts/b2b/import_spec_sheet.py --specs-dir ~/works/specs --check      # 只在本地核对清单与规格表，不连后台

清单里的每个变体都要能在规格表里找到那一行，引用的图片要在那一行的图片里，规格表的每一行都要被恰好一个变体用到，
否则不提交（防止串行、漏行）。裁图与 gif 转 png 用 macOS 的 sips。
商品 key：13 位且校验位正确的 EAN-13 用条码，否则用 表名-行号（如 manukabee-40）。
地址与凭据只从环境变量读取，不打印、不落文件；可选 B2B_IMPORT_CA_FILE（自签名证书）。
退出码：0 成功（含待补事项）；1 接口出错或发布失败；2 参数、环境变量或清单与规格表对不上。不开 canvas 时只用标准库。
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import os
import re
import shutil
import ssl
import subprocess
import sys
import tempfile
import uuid
from dataclasses import dataclass, field
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import spec_sheet  # noqa: E402
from import_site_catalog import MAX_IMAGE_BYTES, Admin, ConfigError, ImportFailed, login, retrying  # noqa: E402

MANIFEST = Path(__file__).resolve().parent / "spec_sheet_cosmetics.json"
LIST_ITEM = 160
INGREDIENTS_MAX = 4000
MAX_MEDIA = 8
MAX_DETAIL = 20
RAW_VALUE_MAX = 1000
LB_PER_KG = 2.20462
G_PER_OZ = 28.3495
ML_PER_FL_OZ = 29.5735
CONTENT_TYPES = {".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".webp": "image/webp"}
# 包装类型（规格表是中文）→ 站点文字
PACKAGE_TYPES = {"塑胶外壳": ("Plastic", "塑料"), "玻璃瓶": ("Glass bottle", "玻璃瓶"), "纸箱": ("Carton", "纸箱")}
# 进内部贸易信息 raw 的列（装箱与物流、原始品名与描述）；成分在展示内容里，价格单独存
RAW_FIELDS = ["name", "description", "itemNo", "item.width", "item.height", "item.depth", "item.netWeight",
              "item.volume", "item.barcode", "item.packageType", "inner.qty", "inner.barcode", "inner.grossWeight",
              "inner.packageType", "inner.width", "inner.height", "inner.depth", "carton.qty", "carton.barcode",
              "carton.grossWeight", "carton.width", "carton.height", "carton.depth", "layer.qty", "pallet.qty",
              "shelfLife", "productionPeriod", "moq"]


class ManifestError(Exception):
    """清单与规格表对不上（不提交）。"""


# ------------------------------------------------------------------ 图片


@dataclass(frozen=True)
class ImageRef:
    sheet: str
    row: int
    image: str
    crop: tuple[int, int] | None = None
    scale: float = 1.0  # 只在合影里用：相对其他单品的大小

    @staticmethod
    def of(d: dict) -> "ImageRef":
        crop = d.get("crop")
        return ImageRef(d["sheet"], int(d["row"]), d["image"], tuple(crop) if crop else None, float(d.get("scale") or 1.0))

    def label(self) -> str:
        return f"{self.sheet}!R{self.row}/{self.image}" + (f"[{self.crop[0]}:{self.crop[1]}]" if self.crop else "")


@dataclass
class Prepared:
    data: bytes
    ext: str
    sha256: str
    source: str


class Images:
    """把清单里的图片引用变成要上传的字节：表内图片原样、裁图与 gif 用 sips 转成 png；按内容 sha256 去重。"""

    def __init__(self, rows: dict[tuple[str, int], spec_sheet.SheetRow], work: Path, canvas: "Canvas | None" = None):
        self.rows = rows
        self.work = work
        self.canvas = canvas
        self.cache: dict[str, Prepared] = {}

    def display(self, ref: ImageRef) -> Prepared:
        """展示图 / 款式图：清单开了 canvas 就排到统一的白底方图上，否则原样。"""
        raw = self.sheet_image(ref)
        if self.canvas is None:
            return raw
        key = "canvas:" + ref.label()
        if key not in self.cache:
            self.cache[key] = prepared(self.canvas.compose([(raw.data, 1.0)]), ".jpg", key)
        return self.cache[key]

    def lineup(self, refs: list[ImageRef], rows: int | None = None) -> Prepared:
        """系列合影：几款单品等高排在一张白底方图上，作系列主图。"""
        if self.canvas is None:
            raise ManifestError("系列合影（cover）需要清单顶层的 canvas")
        key = "lineup:" + "+".join(r.label() + (f"x{r.scale}" if r.scale != 1.0 else "") for r in refs) + f"/{rows}"
        if key not in self.cache:
            data = self.canvas.compose([(self.sheet_image(r).data, r.scale) for r in refs], rows)
            self.cache[key] = prepared(data, ".jpg", key)
        return self.cache[key]

    def sheet_image(self, ref: ImageRef) -> Prepared:
        key = ref.label()
        if key in self.cache:
            return self.cache[key]
        row = self.rows.get((ref.sheet, ref.row))
        if row is None:
            raise ManifestError(f"图片 {key}：规格表没有这一行")
        img = next((i for i in row.images if i.name == ref.image), None)
        if img is None:
            raise ManifestError(f"图片 {key}：这一行的图片里没有 {ref.image}（有 {', '.join(i.name for i in row.images)}）")
        ext = Path(img.name).suffix.lower()
        data = img.data
        if ref.crop:
            src = self.work / f"src-{img.sha256[:16]}{ext}"
            src.write_bytes(data)
            data = crop(src, ref.crop, self.work / f"crop-{img.sha256[:16]}-{ref.crop[0]}-{ref.crop[1]}.png")
            ext = ".png"
        p = prepared(data, ext, key)
        self.cache[key] = p
        return p

    def file(self, path: Path) -> Prepared:
        key = str(path)
        if key in self.cache:
            return self.cache[key]
        ext = path.suffix.lower()
        if ext == ".gif":
            data = to_png(path, self.work / f"gif-{hashlib.sha256(key.encode()).hexdigest()[:16]}.png")
            ext = ".png"
        else:
            data = path.read_bytes()
        p = prepared(data, ext, path.name)
        self.cache[key] = p
        return p


def prepared(data: bytes, ext: str, source: str) -> Prepared:
    ext = ".jpg" if ext == ".jpeg" else ext
    if ext not in CONTENT_TYPES:
        raise ManifestError(f"图片 {source}：不支持的格式 {ext}")
    if len(data) > MAX_IMAGE_BYTES:
        raise ManifestError(f"图片 {source}：超过 10 MB")
    return Prepared(data, ext, hashlib.sha256(data).hexdigest(), source)


def _sips() -> str:
    s = shutil.which("sips")
    if not s:
        raise ConfigError("裁图与 gif 转换需要 macOS 的 sips")
    return s


def image_size(path: Path) -> tuple[int, int]:
    out = subprocess.run([_sips(), "-g", "pixelWidth", "-g", "pixelHeight", str(path)],
                         check=True, capture_output=True, text=True).stdout
    w = int(re.search(r"pixelWidth:\s*(\d+)", out).group(1))
    h = int(re.search(r"pixelHeight:\s*(\d+)", out).group(1))
    return w, h


def crop(src: Path, box: tuple[int, int], out: Path) -> bytes:
    """横向裁 [x0, x1)，整高；输出 png。"""
    w, h = image_size(src)
    # sips 把偏移 0 当作“没给”，会改成居中裁剪：起点至少 1
    x0, x1 = max(1, box[0]), min(w, box[1])
    if x1 - x0 < 50:
        raise ManifestError(f"裁图范围无效：{box}（图宽 {w}）")
    subprocess.run([_sips(), "-s", "format", "png", "-c", str(h), str(x1 - x0), "--cropOffset", "0", str(x0),
                    str(src), "--out", str(out)], check=True, capture_output=True)
    return out.read_bytes()


def to_png(src: Path, out: Path) -> bytes:
    subprocess.run([_sips(), "-s", "format", "png", str(src), "--out", str(out)], check=True, capture_output=True)
    return out.read_bytes()



@dataclass(frozen=True)
class Canvas:
    """统一画布：去掉白边 / 透明边后，把一张或几张图居中排到 size × size 的白底方图上（需要 Pillow）。

    规格表里的图大小、比例、留白各不相同（94×275 的瓶子、3000×4000 里只占一小块的唇膏、带底色的窄条），
    直接上站会参差不齐；统一画布后每张图都是同样的方形、同样的留白。小图最多放大 max_upscale 倍。
    """

    size: int = 1200
    margin: float = 0.07
    max_upscale: float = 3.0
    gap: float = 0.04
    white: int = 244

    @staticmethod
    def of(d: dict | None) -> "Canvas | None":
        if not d:
            return None
        return Canvas(int(d.get("size", 1200)), float(d.get("margin", 0.07)), float(d.get("maxUpscale", 3.0)))

    def trimmed(self, data: bytes):
        """→（去边后的 RGB 图，四边是否都是白底）。透明处按白底算。"""
        from PIL import Image, ImageChops
        import io
        im = Image.open(io.BytesIO(data))
        im.load()
        rgba = im.convert("RGBA")
        flat = Image.new("RGB", rgba.size, (255, 255, 255))
        flat.paste(rgba, mask=rgba.getchannel("A"))
        # 非白像素 = 任一通道低于阈值
        mask = ImageChops.invert(flat).convert("L").point(lambda v: 255 if v > 255 - self.white else 0)
        box = mask.getbbox()
        if box is None:
            raise ManifestError("图片是全白的")
        w, h = flat.size
        on_white = box[0] > 0 and box[1] > 0 and box[2] < w and box[3] < h
        return flat.crop(box), on_white

    def compose(self, items: list[tuple[bytes, float]], rows: int | None = None) -> bytes:
        """items：(图片字节, 相对大小)。同一行底部对齐、整体居中；行数不给时取能让单品最大的那个。"""
        from PIL import Image, ImageDraw
        import io
        tiles = [(*self.trimmed(d), k) for d, k in items]
        inner = self.size * (1 - 2 * self.margin)
        gap = self.size * self.gap

        def layout(n_rows: int):
            per = -(-len(tiles) // n_rows)
            lines = [tiles[i:i + per] for i in range(0, len(tiles), per)]
            # 单位高度 1 时各图的宽高：高 = k，宽 = k × w / h
            unit_w = max(sum(k * t.width / t.height for t, _, k in line) for line in lines)
            unit_h = sum(max(k for _, _, k in line) for line in lines)
            widest = max(len(line) for line in lines)
            h = min((inner - gap * (widest - 1)) / unit_w, (inner - gap * (len(lines) - 1)) / unit_h,
                    min(self.max_upscale * t.height / k for t, _, k in tiles))
            return h, lines

        options = [layout(r) for r in ([rows] if rows else range(1, len(tiles) + 1))]
        h, lines = max(options, key=lambda o: o[0])
        out = Image.new("RGB", (self.size, self.size), (255, 255, 255))
        total_h = sum(max(k for _, _, k in line) * h for line in lines) + gap * (len(lines) - 1)
        y = (self.size - total_h) / 2
        for line in lines:
            line_h = max(k for _, _, k in line) * h
            sized = []
            for t, on_white, k in line:
                th = max(1, round(k * h))
                tw = max(1, round(t.width * th / t.height))
                sized.append((t.resize((tw, th), Image.LANCZOS), on_white))
            x = (self.size - sum(t.width for t, _ in sized) - gap * (len(sized) - 1)) / 2
            for t, on_white in sized:
                pos = (round(x), round(y + line_h - t.height))
                if on_white:
                    out.paste(t, pos)
                else:
                    # 自带底色的图（没有白边可去）加圆角，像一张卡片放在白底上
                    mask = Image.new("L", t.size, 0)
                    ImageDraw.Draw(mask).rounded_rectangle((0, 0, t.width - 1, t.height - 1),
                                                           radius=round(min(t.size) * 0.06), fill=255)
                    out.paste(t, pos, mask)
                x += t.width + gap
            y += line_h + gap
        buf = io.BytesIO()
        out.save(buf, "JPEG", quality=92, optimize=True)
        return buf.getvalue()


# ------------------------------------------------------------------ 取值


def clean(v: str | None) -> str:
    return re.sub(r"[ \t]+", " ", (v or "").strip())


def gtin(row: spec_sheet.SheetRow) -> str:
    code = re.sub(r"\s", "", row.values.get("item.barcode", ""))
    return code if len(code) == 13 and spec_sheet.ean_ok(code) else ""


def product_key(row: spec_sheet.SheetRow) -> str:
    return gtin(row) or f"{re.sub(r'[^a-z0-9]', '', row.sheet.lower())}-{row.row}"


def grams_or_ml(text: str) -> tuple[float, str] | None:
    """“2.8g”“4.5ml”“1.5g+1.5g” → (总量, g|ml)；取不到为 None。"""
    parts = re.findall(r"(\d+(?:\.\d+)?)\s*(g|ml)\b", (text or "").lower())
    if not parts or len({u for _, u in parts}) != 1:
        return None
    return sum(float(n) for n, _ in parts), parts[0][1]


def net_content(row: spec_sheet.SheetRow) -> tuple[float, str] | None:
    gm = grams_or_ml(row.values.get("item.volume", ""))
    if gm is None:
        return None
    n, unit = gm
    return (round(n / G_PER_OZ, 3), "OZ") if unit == "g" else (round(n / ML_PER_FL_OZ, 3), "FL_OZ")


def weight_lb(row: spec_sheet.SheetRow) -> float | None:
    """单品净重：列头是“Net weight in Kilo”，个别格子写成 g（如 0.0028g）也按 kg；没填的用克数容量。"""
    kg = spec_sheet.number(row.values.get("item.netWeight", ""))
    if kg is not None and float(kg) > 0:
        value = float(kg)
    else:
        gm = grams_or_ml(row.values.get("item.volume", ""))
        if gm is None or gm[1] != "g":
            return None
        value = gm[0] / 1000
    return max(0.001, round(value * LB_PER_KG, 3))


def fmt_amount(text: str) -> tuple[str, str] | None:
    """规格表容量 → 站点文字（公制 + 英制）。"""
    parts = re.findall(r"(\d+(?:\.\d+)?)\s*(g|ml)\b", (text or "").lower())
    if not parts:
        return None
    metric = " + ".join(f"{n} {u}" for n, u in parts)
    total, unit = grams_or_ml(text) or (None, None)
    if total is None:
        return metric, metric
    imperial = f"{total / G_PER_OZ:.2f} oz" if unit == "g" else f"{total / ML_PER_FL_OZ:.1f} fl oz"
    return f"{metric} ({imperial})", f"{metric}（{imperial}）"


def dims(row: spec_sheet.SheetRow, prefix: str) -> str:
    vals = [spec_sheet.number(row.values.get(f"{prefix}.{k}", "")) for k in ("width", "height", "depth")]
    return " × ".join(vals) + " cm" if all(vals) else ""


CJK = re.compile(r"[\u4e00-\u9fff]")


@dataclass(frozen=True)
class Ingredients:
    """一行的成分：主成分、其他微量成分（中文标签才有）、是否带“* 表示天然来源成分”注。"""
    main: tuple[str, ...]
    minor: tuple[str, ...]
    natural_note: bool

    def empty(self) -> bool:
        return not self.main and not self.minor

    def plain(self) -> tuple[str, ...]:
        """比较差异用：去掉天然来源星号。"""
        return tuple(t.rstrip("*").strip() for t in self.main + self.minor)


def _tokens(text: str) -> tuple[str, ...]:
    # 中文顿号、全角逗号、半角逗号都是分隔；“1,3-丙二醇”“1,2-HEXANEDIOL”这种数字间的逗号不是
    parts = re.split(r"[、，]|,(?!\d)", text)
    return tuple(re.sub(r"\s+", " ", t).strip(" .;。") for t in parts if t.strip(" .;。"))


def ingredients_of(row: spec_sheet.SheetRow) -> Ingredients:
    t = clean(row.values.get("ingredients"))
    t = re.sub(r"^\s*(INGREDIENTS|成分)\s*[:：]\s*", "", t, flags=re.I)
    note = False
    m = re.search(r"注\s*[:：]\s*\*\s*表示天然来源成分\s*$", t)
    if m:
        note, t = True, t[:m.start()]
    main, _, minor = t.partition("其他微量成分")
    minor = re.sub(r"^\s*[:：]\s*", "", minor)
    return Ingredients(_tokens(main), _tokens(minor), note)


def render_ingredients(ing: Ingredients, lang: str, inci: dict[str, str], ref: str) -> str:
    def word(tok: str) -> str:
        star = "*" if tok.endswith("*") else ""
        base = tok.rstrip("*").strip()
        if lang == "en" and CJK.search(base):
            if base not in inci:
                raise ManifestError(f"{ref}：成分“{base}”没有英文 INCI 名（清单 inciZh）")
            base = inci[base]
        return base + star

    cjk_source = any(CJK.search(t) for t in ing.main + ing.minor)
    sep = "、" if lang == "zh" and cjk_source else ", "
    out = sep.join(word(t) for t in ing.main)
    if ing.minor:
        out += ("\nOther minor ingredients: " if lang == "en" else "\n其他微量成分：") + sep.join(word(t) for t in ing.minor)
    if ing.natural_note:
        out += "\n* Naturally derived ingredient." if lang == "en" else "\n注：* 表示天然来源成分"
    return out


def ingredients_text(row: spec_sheet.SheetRow) -> str:
    return render_ingredients(ingredients_of(row), "zh", {}, row.sheet)


def grouped(variants: list["Variant"], value, sep_en: str, sep_zh: str) -> list[tuple[str, str, str]]:
    """按取值分组（保持首次出现顺序）：[(值, 英文款式名, 中文款式名)]。"""
    order: dict[str, list[Variant]] = {}
    for v in variants:
        order.setdefault(value(v), []).append(v)
    return [(k, sep_en.join(v.name["en"] for v in vs), sep_zh.join(v.name["zh"] for v in vs)) for k, vs in order.items()]


# ------------------------------------------------------------------ 组装


@dataclass
class Variant:
    row: spec_sheet.SheetRow
    name: dict
    image: ImageRef | None


@dataclass
class Built:
    request: dict
    images: dict[str, Prepared] = field(default_factory=dict)   # sha256 → 字节
    placeholders: list[tuple[dict, Prepared]] = field(default_factory=list)  # 待填 key 的图片对象
    mapping: list[dict] = field(default_factory=list)
    notes: list[str] = field(default_factory=list)


def bi(en: str = "", zh: str = "") -> dict:
    return {"en": en, "zh": zh}


def bi_list(d: dict | None) -> dict:
    d = d or {}
    return {"en": list(d.get("en") or []), "zh": list(d.get("zh") or [])}


def spec_row(name_en: str, name_zh: str, value_en: str, value_zh: str, ref: str) -> dict:
    for text in (name_en, name_zh, value_en, value_zh):
        if len(text) > LIST_ITEM:
            raise ManifestError(f"{ref}：规格“{name_zh}”超过 {LIST_ITEM} 字：{text[:40]}…")
    return {"name": bi(name_en, name_zh), "value": bi(value_en, value_zh)}


def per_variant(groups: list[tuple[str, str, str]], fmt) -> tuple[str, str]:
    """一组时直接给值；多组时“款式：值”用分号连起来。fmt(值) → (英文, 中文)。"""
    if len(groups) == 1:
        return fmt(groups[0][0])
    en = "; ".join(f"{gen}: {fmt(k)[0]}" for k, gen, _ in groups)
    zh = "；".join(f"{gzh}：{fmt(k)[1]}" for k, _, gzh in groups)
    return en, zh


def specs_for(s: dict, brand: dict, variants: list[Variant], notes: list[str]) -> list[dict]:
    ref = s["ref"]
    rows = [spec_row("Brand", "品牌", brand["en"], brand["zh"], ref)]

    amounts = grouped(variants, lambda v: v.row.values.get("item.volume", ""), ", ", "、")
    if all(fmt_amount(k) for k, _, _ in amounts):
        metric = {k: fmt_amount(k)[0].split(" (")[0] for k, _, _ in amounts}
        if len(amounts) == 1 or all(v.name["en"] == metric[v.row.values.get("item.volume", "")] for v in variants):
            en = " / ".join(fmt_amount(k)[0] for k, _, _ in amounts)
            zh = " / ".join(fmt_amount(k)[1] for k, _, _ in amounts)
        else:
            en, zh = per_variant(amounts, fmt_amount)
        rows.append(spec_row("Net content", "净含量", en, zh, ref))
    else:
        notes.append(f"{ref}：有款式的容量读不出（{', '.join(k for k, _, _ in amounts)}），未写净含量")

    sizes = grouped(variants, lambda v: dims(v.row, "item"), ", ", "、")
    if all(k for k, _, _ in sizes):
        en, zh = per_variant(sizes, lambda k: (k, k))
        if len(en) <= LIST_ITEM and len(zh) <= LIST_ITEM:
            rows.append(spec_row("Unit size (W × H × D)", "单品尺寸（长 × 高 × 宽）", en, zh, ref))
        else:
            notes.append(f"{ref}：单品尺寸按款式列出超过 {LIST_ITEM} 字，未写")

    types = list(dict.fromkeys(v.row.values.get("item.packageType", "") for v in variants))
    if all(t in PACKAGE_TYPES for t in types):
        rows.append(spec_row("Unit packaging", "单品包装", " / ".join(PACKAGE_TYPES[t][0] for t in types),
                             " / ".join(PACKAGE_TYPES[t][1] for t in types), ref))
    elif any(types):
        notes.append(f"{ref}：包装类型 {types} 没有对应译文，未写")

    shelf = list(dict.fromkeys(clean(v.row.values.get("shelfLife")) for v in variants))
    if len(shelf) == 1 and (m := re.fullmatch(r"(\d+)\s*years?", shelf[0], flags=re.I)):
        n = m.group(1)
        rows.append(spec_row("Shelf life", "保质期", f"{n} years" if n != "1" else "1 year", f"{n} 年", ref))

    with_code = [v for v in variants if gtin(v.row)]
    if with_code:
        en = "EAN-13 on every unit" if len(with_code) == len(variants) else "EAN-13 on most variants"
        zh = "每件带 EAN-13 条码" if len(with_code) == len(variants) else "多数款式带 EAN-13 条码"
        rows.append(spec_row("Barcode", "条码", en, zh, ref))
    return rows


def pack_lines(v: Variant) -> tuple[list[str], list[str]]:
    r = v.row.values
    en, zh = [], []
    if spec_sheet.number(r.get("inner.qty", "")):
        q = spec_sheet.number(r["inner.qty"])
        extra = ", ".join(x for x in (dims(v.row, "inner"), _kg(r.get("inner.grossWeight"))) if x)
        en.append(f"{q} pcs per inner box" + (f" ({extra})" if extra else ""))
        zh.append(f"中包 {q} 件" + (f"（{extra}）" if extra else ""))
    if spec_sheet.number(r.get("carton.qty", "")):
        q = spec_sheet.number(r["carton.qty"])
        extra = ", ".join(x for x in (dims(v.row, "carton"), _kg(r.get("carton.grossWeight"))) if x)
        en.append(f"{q} pcs per carton" + (f" ({extra})" if extra else ""))
        zh.append(f"外箱 {q} 件" + (f"（{extra}）" if extra else ""))
    return en, zh


def _kg(text: str | None) -> str:
    n = spec_sheet.number(text or "")
    return f"{n} kg" if n else ""


def packaging_for(s: dict, variants: list[Variant]) -> dict:
    groups: dict[tuple, list[Variant]] = {}
    for v in variants:
        en, zh = pack_lines(v)
        groups.setdefault((tuple(en), tuple(zh)), []).append(v)
    labelled = []
    for (en, zh), vs in groups.items():
        labelled.append((", ".join(v.name["en"] for v in vs), "、".join(v.name["zh"] for v in vs), en, zh))
    if len(groups) == 1:
        out_en, out_zh = list(labelled[0][2]), list(labelled[0][3])
    else:
        # 几组装箱不同：每组一行（中包与外箱并在一起）；有一组并起来放不下，就全部仍然中包、外箱各一行
        out_en = [f"{le}: {'; '.join(en)}" for le, _, en, _ in labelled if en]
        out_zh = [f"{lz}：{'；'.join(zh)}" for _, lz, _, zh in labelled if zh]
        if max((len(x) for x in out_en + out_zh), default=0) > LIST_ITEM:
            out_en = [f"{le}: {x}" for le, _, en, _ in labelled for x in en]
            out_zh = [f"{lz}：{x}" for _, lz, _, zh in labelled for x in zh]
    for text in out_en + out_zh:
        if len(text) > LIST_ITEM:
            raise ManifestError(f"{s['ref']}：包装一行超过 {LIST_ITEM} 字：{text[:40]}…")
    return {"en": out_en, "zh": out_zh}


def ingredients_for(s: dict, variants: list[Variant], inci: dict[str, str], notes: list[str]) -> dict:
    """款式之间成分相同就只写一份；不同就按款式分组列出；分组全文超过上限时，第一组全文、其余组只写与它的差异
    （规格表原文另存内部贸易信息 raw，不丢）。"""
    ref = s["ref"]
    parsed = [(v, ingredients_of(v.row)) for v in variants]
    if all(ing.empty() for _, ing in parsed):
        notes.append(f"{ref}：规格表没有成分")
        return bi()
    groups: dict[Ingredients, list[Variant]] = {}
    for v, ing in parsed:
        groups.setdefault(ing, []).append(v)
    items = [(ing, ", ".join(v.name["en"] for v in vs), "、".join(v.name["zh"] for v in vs)) for ing, vs in groups.items()]
    if len(items) == 1:
        ing = items[0][0]
        return bi(render_ingredients(ing, "en", inci, ref), render_ingredients(ing, "zh", inci, ref))
    en = "\n\n".join(f"{gen}:\n{render_ingredients(ing, 'en', inci, ref)}" for ing, gen, _ in items if not ing.empty())
    zh = "\n\n".join(f"{gzh}：\n{render_ingredients(ing, 'zh', inci, ref)}" for ing, _, gzh in items if not ing.empty())
    if len(en) <= INGREDIENTS_MAX and len(zh) <= INGREDIENTS_MAX:
        return bi(en, zh)
    first, fen, fzh = items[0]
    en_parts = [f"{fen}:\n{render_ingredients(first, 'en', inci, ref)}"]
    zh_parts = [f"{fzh}：\n{render_ingredients(first, 'zh', inci, ref)}"]
    tr = lambda t: inci.get(t, t)  # noqa: E731  按英文名比较：“香精”与“（日用）香精”算同一成分
    base = [tr(t) for t in first.plain()]
    for ing, gen, gzh in items[1:]:
        cur = [tr(t) for t in ing.plain()]
        added = [t for t in ing.plain() if tr(t) not in base]
        removed = [t for t in first.plain() if tr(t) not in cur]
        if not added and not removed:
            if cur == base:
                en_parts.append(f"{gen}: same ingredients as above (natural-origin marks differ slightly).")
                zh_parts.append(f"{gzh}：成分同上（天然来源标注略有不同）。")
            else:
                en_parts.append(f"{gen}: same ingredients as above, listed in a different order.")
                zh_parts.append(f"{gzh}：成分同上，排列顺序不同。")
            continue
        diff_en = "; ".join(x for x in (
            ("adds " + ", ".join(tr(t) for t in added)) if added else "",
            ("without " + ", ".join(tr(t) for t in removed)) if removed else "") if x)
        diff_zh = "；".join(x for x in (
            ("增加 " + "、".join(added)) if added else "",
            ("不含 " + "、".join(removed)) if removed else "") if x)
        en_parts.append(f"{gen}: as above, {diff_en}.")
        zh_parts.append(f"{gzh}：同上，{diff_zh}。")
    en, zh = "\n\n".join(en_parts), "\n\n".join(zh_parts)
    if len(en) > INGREDIENTS_MAX or len(zh) > INGREDIENTS_MAX:
        raise ManifestError(f"{ref}：成分表超过 {INGREDIENTS_MAX} 字")
    notes.append(f"{ref}：各款成分全文超过 {INGREDIENTS_MAX} 字，站点写第一款全文与其余款的差异（原文在内部贸易信息）")
    return bi(en, zh)


def trade_for(sheet: spec_sheet.Sheet, row: spec_sheet.SheetRow, notes: list[str]) -> dict:
    price = spec_sheet.number(row.values.get("price", ""))
    raw = {}
    for f in RAW_FIELDS:
        v = clean(row.values.get(f))
        if v:
            raw[f] = v[:RAW_VALUE_MAX]
    raw["sheet"] = sheet.name
    ing = clean(row.values.get("ingredients"))
    for i in range(0, len(ing), RAW_VALUE_MAX):
        raw[f"ingredients.{i // RAW_VALUE_MAX + 1}"] = ing[i:i + RAW_VALUE_MAX]
    if not price:
        notes.append(f"{sheet.name} 第 {row.row} 行：没有底价")
    return {
        "floorPrice": float(price) if price else None,
        "currency": sheet.currency or None,
        "incoterm": sheet.terms or None,
        "moqQty": spec_sheet.moq_qty(row.values.get("moq", "")),
        "sourceRef": f"{sheet.name}!R{row.row}",
        "raw": raw,
    }


def build(manifest: dict, sheets: list[spec_sheet.Sheet], cut_dir: Path | None, work: Path,
          only: set[str] | None = None) -> Built:
    by_name = {s.name: s for s in sheets}
    rows = {(r.sheet, r.row): r for s in sheets for r in s.rows}
    try:
        canvas = Canvas.of(manifest.get("canvas"))
        if canvas:
            import PIL  # noqa: F401
    except ImportError as e:
        raise ConfigError("清单开了 canvas（统一白底方图），需要 Pillow：pip install pillow") from e
    images = Images(rows, work, canvas)
    built = Built(request={})
    used: dict[tuple[str, int], str] = {}

    def image_obj(p: Prepared) -> dict:
        obj = {"sha256": p.sha256, "key": None}
        built.images[p.sha256] = p
        built.placeholders.append((obj, p))
        return obj

    c = manifest["category"]
    cover = images.sheet_image(ImageRef.of(c["cover"]))
    category = {"slug": c["slug"], "sort": c["sort"], "name": c["name"], "intro": c["intro"],
                "cover": image_obj(cover), "coverAlt": c["coverAlt"], "backendCategoryName": c["backendCategoryName"]}
    common = manifest.get("common") or {}
    listings = []
    for s in manifest["series"]:
        ref = s["ref"]
        brand = manifest["brands"][s["brand"]]
        variants = []
        for vd in s["variants"]:
            key = (vd["sheet"], int(vd["row"]))
            if key not in rows:
                raise ManifestError(f"{ref}：规格表 {vd['sheet']} 没有第 {vd['row']} 行")
            if key in used:
                raise ManifestError(f"{ref}：{vd['sheet']} 第 {vd['row']} 行已被 {used[key]} 用过")
            used[key] = ref
            variants.append(Variant(rows[key], vd["name"], ImageRef.of(vd["image"]) if vd.get("image") else None))
        if only and ref not in only:
            continue
        notes = built.notes
        media = [images.display(ImageRef.of(m)) for m in s["media"]]
        if s.get("cover"):
            media.insert(0, images.lineup([ImageRef.of(m) for m in s["cover"]["images"]], s["cover"].get("rows")))
        media = list({p.sha256: p for p in media}.values())
        if len(media) > MAX_MEDIA:
            raise ManifestError(f"{ref}：展示图超过 {MAX_MEDIA} 张")
        details: list[Prepared] = []
        if s.get("detail"):
            if cut_dir is None:
                raise ManifestError(f"{ref}：需要切图目录")
            d = cut_dir / s["detail"]["dir"]
            if not d.is_dir():
                raise ManifestError(f"{ref}：切图目录不存在：{d}")
            skip = set(s["detail"].get("skip") or [])
            files = sorted(p for p in d.iterdir() if p.is_file() and not p.name.startswith(".") and p.name not in skip)
            details = [images.file(p) for p in files]
            if len(details) > MAX_DETAIL:
                raise ManifestError(f"{ref}：详情长图超过 {MAX_DETAIL} 张")
        products = []
        for v in variants:
            p_img = images.display(v.image) if v.image else None
            net = net_content(v.row)
            key = product_key(v.row)
            if not gtin(v.row) and v.row.values.get("item.barcode"):
                notes.append(f"{ref} {v.name['zh']}：条码 {v.row.values['item.barcode']} 不是有效的 EAN-13，未作 GTIN")
            products.append({
                "key": key,
                "titleEn": f"{s['title']['en']} – {v.name['en']}",
                "gtin": gtin(v.row) or None,
                "variantName": v.name,
                "weightLb": weight_lb(v.row),
                "netValue": net[0] if net else None,
                "netUnit": net[1] if net else None,
                "image": image_obj(p_img) if p_img else None,
                "trade": trade_for(by_name[v.row.sheet], v.row, notes),
            })
            built.mapping.append({
                "ref": ref, "slug": s["slug"], "variant_en": v.name["en"], "variant_zh": v.name["zh"], "key": key,
                "sheet": v.row.sheet, "row": v.row.row, "image": v.image.label() if v.image else "",
                "image_sha256": p_img.sha256 if p_img else "", "main_sha256": media[0].sha256 if media else "",
            })
        content = {
            "title": s["title"], "shortText": s["short"], "description": s["description"], "badge": bi(),
            "highlights": bi_list(s.get("highlights")), "tags": bi_list(s.get("tags")),
            "useCases": s.get("useCases") or bi(), "specs": specs_for(s, brand, variants, notes),
            "customization": bi(), "customOptions": bi_list(None), "packaging": packaging_for(s, variants),
            "moq": common.get("moq") or bi(), "sample": common.get("sample") or bi(), "leadTime": bi(),
            "documents": bi(), "moqQty": spec_sheet.moq_qty(variants[0].row.values.get("moq", "")),
            "ingredients": ingredients_for(s, variants, manifest.get("inciZh") or {}, notes), "variants": [], "detailImages": [],
        }
        listings.append({
            "refNo": ref, "slug": s["slug"], "sort": s["sort"], "familyNameEn": s["family"], "content": content,
            "media": [image_obj(p) for p in media], "detailImages": [image_obj(p) for p in details],
            "products": products,
        })
    if not only:
        unused = sorted(set(rows) - set(used))
        if unused:
            raise ManifestError("规格表这些行没有进清单：" + ", ".join(f"{s} 第 {r} 行" for s, r in unused))
    built.request = {"category": category, "listings": listings}
    return built


# ------------------------------------------------------------------ 上传与提交


def attach(a: Admin | None, built: Built, dry_run: bool, out) -> None:
    hashes = sorted(built.images)
    known: dict[str, str] = {}
    if a is not None:
        for i in range(0, len(hashes), 1000):
            _, r = a.request("POST", "/api/admin/v1/b2b/import/images", {"sha256s": hashes[i:i + 1000]})
            known.update((r or {}).get("keys") or {})
    keys = dict(known)
    uploaded = 0
    for h in hashes:
        if h in keys:
            continue
        p = built.images[h]
        if dry_run or a is None:
            keys[h] = f"product/b2b-import/dry-run/{h}{p.ext}"
            continue
        ctype = CONTENT_TYPES[p.ext]
        _, ticket = retrying(lambda: a.request("POST", "/api/admin/v1/b2b/media/uploads",
                                               {"fileName": f"{h[:16]}{p.ext}", "contentType": ctype,
                                                "sizeBytes": len(p.data)}))
        a.upload(ticket, p.data)
        keys[h] = ticket["objectKey"]
        uploaded += 1
    for obj, p in built.placeholders:
        obj["key"] = keys[p.sha256]
    for m in built.mapping:
        m["image_key"] = keys.get(m["image_sha256"], "") if m["image_sha256"] else ""
    print(f"图片：共 {len(hashes)} 张不同内容，已有 {len(known)}，" +
          ("预演不上传" if dry_run or a is None else f"新上传 {uploaded}"), file=out)


def print_report(rep: dict, out) -> None:
    for label, k in (("系列", "listings"), ("内部贸易信息", "trades"), ("类目", "category")):
        c = rep.get(k) or {}
        print(f"{label}：新建 {c.get('created', 0)}，更新 {c.get('updated', 0)}，没变 {c.get('unchanged', 0)}", file=out)
    print(f"新建变体产品：{rep.get('productsCreated', 0)}", file=out)
    todos = rep.get("todos") or []
    print(f"待补事项 {len(todos)} 条" + ("：" if todos else ""), file=out)
    for t in todos:
        print(f"  - [{t.get('field')}] {t.get('refNo')} {t.get('code', '')}：{t.get('note')}", file=out)


def publish(a: Admin, refs: set[str], out) -> int:
    drafts, page = [], 1
    while True:
        _, r = a.request("GET", f"/api/admin/v1/b2b/listings?status=DRAFT&page={page}&size=100")
        drafts += [i for i in (r or {}).get("items") or [] if i["refNo"] in refs]
        if page * 100 >= (r or {}).get("total", 0):
            break
        page += 1
    ok = failed = 0
    for item in sorted(drafts, key=lambda i: i["refNo"]):
        st, body = a.request("POST", f"/api/admin/v1/b2b/listings/{item['id']}/publish", {"version": item["version"]},
                             {"Idempotency-Key": str(uuid.uuid4())}, check=False)
        if 200 <= st < 300:
            ok += 1
        else:
            failed += 1
            reasons = ((body or {}).get("details") or {}).get("reasons") or []
            why = ", ".join(x.get("text") or x.get("key") or "" for x in reasons if isinstance(x, dict))
            print(f"  发布失败 {item['refNo']}：{st} {(body or {}).get('code') or ''} {why}".rstrip(), file=out)
    print(f"发布：成功 {ok}，失败 {failed}", file=out)
    return failed


def write_mapping(path: Path, built: Built) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    cols = ["ref", "slug", "variant_en", "variant_zh", "key", "sheet", "row", "image", "image_sha256", "image_key",
            "main_sha256"]
    with path.open("w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=cols, extrasaction="ignore")
        w.writeheader()
        w.writerows(built.mapping)


def write_images(directory: Path, built: Built) -> None:
    """每个系列的展示图（m 序号）与款式图（v 序号）按上传的字节写出来，供上传前人工看一遍。"""
    directory.mkdir(parents=True, exist_ok=True)
    for l in built.request["listings"]:
        shots = [(f"m{i + 1}", m) for i, m in enumerate(l["media"])]
        shots += [(f"v{i + 1}", p["image"]) for i, p in enumerate(l["products"]) if p["image"]]
        for tag, obj in shots:
            p = built.images[obj["sha256"]]
            (directory / f"{l['refNo']}-{tag}{p.ext}").write_bytes(p.data)


def parse_args(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--specs-dir", required=True, help="规格表与切图所在目录（只读）")
    p.add_argument("--manifest", default=str(MANIFEST), help="清单（默认 scripts/b2b/spec_sheet_cosmetics.json）")
    p.add_argument("--only", action="append", help="只导入这些系列编号（可多次）；不做“每行都被用到”的核对")
    p.add_argument("--check", action="store_true", help="只在本地核对清单与规格表、生成请求，不连后台")
    p.add_argument("--dry-run", action="store_true", help="预演：不上传图片、不写库")
    p.add_argument("--publish", action="store_true", help="导入后对导入的草稿调普通发布接口")
    p.add_argument("--overwrite-manual", action="store_true", help="后台人工改过的也覆盖（默认不覆盖，进待补）")
    p.add_argument("--mapping-out", help="把 系列 / 款式 / 行 / 图片 sha256 对照写成 CSV（不含价格）")
    p.add_argument("--images-out", help="--check 时把每个系列要上传的展示图与款式图写到这个目录（上传前先看一遍）")
    p.add_argument("--request-out", help="--check 时把请求 JSON 写到这里（含底价，只放本机缓存目录）")
    args = p.parse_args(argv)
    if args.publish and (args.dry_run or args.check):
        p.error("--publish 不能与 --dry-run / --check 同用")
    return args


def main(argv=None, env=None, out=None) -> int:
    out = out or sys.stdout
    env = os.environ if env is None else env
    args = parse_args(argv)
    try:
        manifest = json.loads(Path(args.manifest).read_text(encoding="utf-8"))
        specs = Path(args.specs_dir).expanduser()
        workbook = specs / manifest["workbook"]
        if not workbook.is_file():
            raise ConfigError(f"找不到规格表：{workbook.name}")
        cut = specs / manifest["cutDir"] if manifest.get("cutDir") else None
        sheets = spec_sheet.read(str(workbook))
        with tempfile.TemporaryDirectory(prefix="spec-sheet-") as tmp:
            built = build(manifest, sheets, cut, Path(tmp), set(args.only) if args.only else None)
            for n in built.notes:
                print(f"提示：{n}", file=out)
            if args.check:
                attach(None, built, True, out)
                if args.request_out:
                    Path(args.request_out).write_text(json.dumps(built.request, ensure_ascii=False, indent=1))
                if args.mapping_out:
                    write_mapping(Path(args.mapping_out).expanduser(), built)
                if args.images_out:
                    write_images(Path(args.images_out).expanduser(), built)
                print(f"清单核对通过：{len(built.request['listings'])} 个系列，"
                      f"{sum(len(l['products']) for l in built.request['listings'])} 个款式", file=out)
                return 0
            base = env.get("B2B_IMPORT_BASE_URL")
            if not base:
                raise ConfigError("缺少 B2B_IMPORT_BASE_URL")
            ca = env.get("B2B_IMPORT_CA_FILE")
            a = Admin(base, ssl.create_default_context(cafile=ca) if ca else None)
            login(a, env)
            attach(a, built, args.dry_run, out)
            q = f"dryRun={'true' if args.dry_run else 'false'}&overwriteManual={'true' if args.overwrite_manual else 'false'}"
            headers = {} if args.dry_run else {"Idempotency-Key": str(uuid.uuid4())}
            _, rep = a.request("POST", f"/api/admin/v1/b2b/import/spec-sheet?{q}", built.request, headers)
            print("（预演，没有写库）" if args.dry_run else "已导入草稿", file=out)
            print_report(rep or {}, out)
            if args.mapping_out:
                write_mapping(Path(args.mapping_out).expanduser(), built)
            if args.publish:
                return 1 if publish(a, {l["refNo"] for l in built.request["listings"]}, out) else 0
            return 0
    except (ConfigError, ManifestError) as e:
        print(f"错误：{e}", file=sys.stderr)
        return 2
    except ImportFailed as e:
        print(f"失败：{e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
