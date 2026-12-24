#!/usr/bin/env python3
"""生产数据初始化（迭代 4 切片 3；docs/runbook/data-init.md）。与环境无关：经管理后台接口幂等写入初始化包 deploy/init/，
任意环境（staging、生产）用同一份数据与同一脚本；只用标准库，不放任何密钥。

    scripts/ops/init-data.py --admin https://admin.example.com                  # 预演（默认）：只打印将要创建 / 存在差异的项
    scripts/ops/init-data.py --admin https://admin.example.com --apply          # 写入（只建缺失项，已存在的不改）
    scripts/ops/init-data.py --admin ... --apply --update                       # 另把已存在但与初始化包不一致的类目税码、运费模板规则改成包内值
    scripts/ops/init-data.py --admin ... --apply --config-sql-container shop-staging-mysql-1   # 同时经 docker exec 执行 config.sql
    scripts/ops/init-data.py --admin ... --opening-inventory deploy/init/opening-inventory.json [--apply]  # 期初库存（每仓一次）
    scripts/ops/init-data.py --admin http://localhost:8001 --only promotions [--apply]   # 只建营销活动（如 dev 上的满 $75 包邮）

幂等键：属性 code；类目 = 同一父类目下的名称；前台类目同理；运费模板 = 名称；仓库 = code（draft = true 的条目跳过）；
营销活动（promotion.json，满 $75 包邮）= type + 名称（已存在不覆盖，只报告差异；草稿 / 暂停时按 activate 上线）。
类目属性模板只在类目还没有模板时写入（已有模板视为运营维护过，只报告差异）。
config.sql（sys_config / feature_flag 生产默认值，INSERT IGNORE）不经接口：用 --config-sql-container（compose 部署）
或由 DBA 用 mysql 客户端执行。

凭据（不写入仓库、不打印）：管理员邮箱 --admin-email（默认 admin@example.test）、密码 INIT_ADMIN_PASSWORD（缺省交互输入）、
TOTP 验证码 INIT_ADMIN_TOTP（缺省交互输入）或 TOTP 密钥 INIT_ADMIN_TOTP_SECRET。写操作都记审计日志（操作人 = 登录的员工）。
退出码：0 成功（预演无错误）；1 接口错误；2 参数错误。
"""

from __future__ import annotations

import argparse
import base64
import getpass
import hashlib
import hmac
import http.cookiejar
import json
import os
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
UA = "yuanyuan-init-data/1.0"


class InitError(RuntimeError):
    pass


class Admin:
    def __init__(self, base: str):
        self.base = base.rstrip("/")
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))

    def _xsrf(self) -> str:
        for c in self.jar:
            if c.name == "XSRF-TOKEN":
                return c.value
        self.request("GET", "/api/admin/v1/session", check=False)
        return next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), "")

    def request(self, method: str, path: str, body=None, check: bool = True):
        h = {"Content-Type": "application/json", "User-Agent": UA}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self._xsrf()
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.base + path, data=data, method=method, headers=h)
        try:
            with self.opener.open(req, timeout=30) as r:
                status, text = r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            status, text = e.code, e.read().decode()
        if check and not 200 <= status < 300:
            raise InitError(f"{method} {path} → {status} {text[:300]}")
        return status, (json.loads(text) if text else None)

    def get(self, path):
        return self.request("GET", path)[1]

    def post(self, path, body=None):
        return self.request("POST", path, body)[1]

    def put(self, path, body=None):
        return self.request("PUT", path, body)[1]


def totp(secret: str) -> str:
    key = base64.b32decode(secret.upper() + "=" * (-len(secret) % 8))
    h = hmac.new(key, struct.pack(">Q", int(time.time() // 30)), hashlib.sha1).digest()
    o = h[-1] & 0x0F
    return f"{(struct.unpack('>I', h[o:o + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


class Init:
    def __init__(self, args, admin: Admin | None):
        self.args = args
        self.a = admin
        self.apply = args.apply
        self.planned: list[str] = []
        self.diffs: list[str] = []
        self.created = 0

    # ------------------------------------------------------------ 输出

    def plan(self, text: str):
        self.planned.append(text)
        print(("  [CREATE] " if self.apply else "  [PLAN]   ") + text)

    def diff(self, text: str):
        self.diffs.append(text)
        print("  [DIFF]   " + text)

    def same(self, text: str):
        print("  [OK]     " + text)

    # ------------------------------------------------------------ 属性

    def attributes(self, spec) -> dict[str, str]:
        print("==> 属性")
        existing = {x["code"]: x for x in self.a.get("/api/admin/v1/catalog/attributes")}
        ids = {c: x["attributeId"] for c, x in existing.items()}
        for at in spec:
            if at["code"] in existing:
                have = {v["value"] for v in existing[at["code"]].get("values") or []}
                missing = [v for v in at.get("values", []) if v not in have]
                (self.diff(f"属性 {at['code']} 缺少可选值 {missing}（运营在后台补充）") if missing else self.same(f"属性 {at['code']}"))
                continue
            self.plan(f"属性 {at['code']}（{at['type']} / {at['inputType']}）")
            if self.apply:
                body = {k: at.get(k) for k in ("code", "name", "type", "inputType", "unit")}
                body["values"] = at.get("values", [])
                ids[at["code"]] = self.a.post("/api/admin/v1/catalog/attributes", body)["id"]
                self.created += 1
        return ids

    # ------------------------------------------------------------ 后台类目

    def categories(self, spec, defaults, attr_ids) -> dict[str, str]:
        print("==> 后台类目（税码、默认退货政策、属性模板）")
        tree = self.a.get("/api/admin/v1/catalog/categories")
        paths: dict[str, str] = {}
        self._walk(spec, tree, None, "", defaults, attr_ids, paths)
        return paths

    def _walk(self, nodes, existing_children, parent_id, prefix, defaults, attr_ids, paths):
        for n in nodes:
            path = f"{prefix}/{n['name']}" if prefix else n["name"]
            leaf = not n.get("children")
            have = next((c for c in existing_children or [] if c["name"] == n["name"]), None)
            want_tax = n.get("taxCode", defaults["taxCode"]) if leaf else n.get("taxCode")
            body = {
                "parentId": parent_id,
                "name": n["name"],
                "sort": n.get("sort"),
                "taxCode": want_tax,
                "defaultReturnPolicy": n.get("defaultReturnPolicy", defaults.get("defaultReturnPolicy")),
                "defaultHandlingDays": n.get("defaultHandlingDays", defaults.get("defaultHandlingDays")),
            }
            if have is None:
                self.plan(f"类目 {path}" + (f"（税码 {want_tax}）" if want_tax else ""))
                cid = None
                if self.apply:
                    cid = self.a.post("/api/admin/v1/catalog/categories", body)["id"]
                    self.created += 1
            else:
                cid = have["categoryId"]
                if want_tax and have.get("taxCode") != want_tax:
                    if self.apply and self.args.update:
                        self.a.put(f"/api/admin/v1/catalog/categories/{cid}", body)
                        self.plan(f"类目 {path} 税码 {have.get('taxCode')} → {want_tax}（--update）")
                    else:
                        self.diff(f"类目 {path} 税码 {have.get('taxCode')}，初始化包为 {want_tax}（--update 覆盖）")
                else:
                    self.same(f"类目 {path}")
            if cid:
                paths[path] = cid
            if not leaf:
                self._walk(n["children"], have.get("children") if have else [], cid, path, defaults, attr_ids, paths)
            elif n.get("template"):
                self.template(path, cid, n["template"], attr_ids)

    def template(self, path, cid, items, attr_ids):
        if cid is None:
            self.plan(f"类目模板 {path}：{[i['code'] for i in items]}")
            return
        current = self.a.get(f"/api/admin/v1/catalog/categories/{cid}/template")
        have = [x.get("code") for x in (current or {}).get("attributes") or []]
        want = [i["code"] for i in items]
        if have:
            (self.same(f"类目模板 {path}") if sorted(have) == sorted(want)
             else self.diff(f"类目模板 {path} 现为 {have}，初始化包为 {want}（已有模板不覆盖）"))
            return
        missing = [c for c in want if c not in attr_ids]
        if missing:
            raise InitError(f"类目模板 {path} 引用了不存在的属性 {missing}")
        self.plan(f"类目模板 {path}：{want}")
        if self.apply:
            self.a.put(
                f"/api/admin/v1/catalog/categories/{cid}/template",
                {"items": [{"attributeId": attr_ids[i["code"]], "required": bool(i.get("required")),
                            "searchable": bool(i.get("searchable")), "sort": idx * 10} for idx, i in enumerate(items)]},
            )
            self.created += 1

    # ------------------------------------------------------------ 前台类目

    def frontend(self, spec, paths):
        print("==> 前台类目与绑定")
        tree = self.a.get("/api/admin/v1/catalog/frontend-categories")
        self._fwalk(spec, tree, None, "", paths)

    def _fwalk(self, nodes, existing, parent_id, prefix, paths):
        for n in nodes:
            path = f"{prefix}/{n['name']}" if prefix else n["name"]
            have = next((c for c in existing or [] if c["name"] == n["name"]), None)
            fid = have["frontendCategoryId"] if have else None
            if have is None:
                self.plan(f"前台类目 {path}")
                if self.apply:
                    fid = self.a.post("/api/admin/v1/catalog/frontend-categories",
                                      {"parentId": parent_id, "name": n["name"], "sort": n.get("sort"), "enabled": True})["id"]
                    self.created += 1
            else:
                self.same(f"前台类目 {path}")
            if n.get("bind"):
                want = [paths.get(p) for p in n["bind"]]
                if fid is None or None in want:
                    self.plan(f"前台类目 {path} 绑定 {n['bind']}")
                else:
                    current = sorted((have or {}).get("categoryIds") or [])
                    if current != sorted(want):
                        if current and not self.args.update:
                            self.diff(f"前台类目 {path} 已绑定 {len(current)} 个后台类目，与初始化包不同（--update 覆盖）")
                        else:
                            self.plan(f"前台类目 {path} 绑定 {n['bind']}")
                            if self.apply:
                                self.a.put(f"/api/admin/v1/catalog/frontend-categories/{fid}/bindings", {"categoryIds": want})
                    else:
                        self.same(f"前台类目 {path} 绑定")
            if n.get("children"):
                self._fwalk(n["children"], (have or {}).get("children") or [], fid, path, paths)

    # ------------------------------------------------------------ 运费模板与仓库

    def freight(self, spec):
        print("==> 运费模板")
        existing = {t["name"]: t for t in self.a.get("/api/admin/v1/fulfillment/freight-templates")}
        for t in spec:
            body = {k: t[k] for k in ("name", "deliveryBy", "chargeMode", "isDefault")}
            body["rules"] = [self._rule(r) for r in t["rules"]]
            have = existing.get(t["name"])
            if have is None:
                self.plan(f"运费模板 {t['name']}（{len(t['rules'])} 条规则）")
                if self.apply:
                    self.a.post("/api/admin/v1/fulfillment/freight-templates", body)
                    self.created += 1
                continue
            if self._norm(have["rules"]) == self._norm(body["rules"]) and have.get("isDefault") == t["isDefault"]:
                self.same(f"运费模板 {t['name']}")
            elif self.apply and self.args.update:
                self.a.put(f"/api/admin/v1/fulfillment/freight-templates/{have['templateId']}", {**body, "version": have["version"]})
                self.plan(f"运费模板 {t['name']} 规则按初始化包替换（--update）")
            else:
                self.diff(f"运费模板 {t['name']} 与初始化包不一致（--update 覆盖）")

    @staticmethod
    def _rule(r):
        m = lambda v: {"amount": v, "currency": "USD"}  # noqa: E731
        return {"serviceLevel": r["serviceLevel"], "regionType": r["regionType"], "regionCodes": r.get("regionCodes") or [],
                "undeliverable": r["undeliverable"], "firstUnit": r["firstUnit"], "firstFee": m(r["firstFee"]),
                "additionalUnit": r["additionalUnit"], "additionalFee": m(r["additionalFee"]), "priority": r["priority"]}

    @staticmethod
    def _norm(rules):
        def amt(x):
            return f"{float((x or {}).get('amount') or 0):.2f}"

        return sorted(
            (r["serviceLevel"], r["regionType"], tuple(sorted(r.get("regionCodes") or [])), bool(r["undeliverable"]),
             str(int(float(r["firstUnit"]))), amt(r.get("firstFee")), str(int(float(r.get("additionalUnit") or 0))),
             amt(r.get("additionalFee")), int(r["priority"]))
            for r in rules)

    def warehouses(self, spec):
        print("==> 仓库")
        existing = {w["code"]: w for w in self.a.get("/api/admin/v1/inventory/warehouses")}
        for w in spec:
            if w.get("draft"):
                print(f"  [SKIP]   仓库 {w['code']}：draft（{w.get('_todo', '待补充真实信息')}）")
                continue
            if w["code"] in existing:
                self.same(f"仓库 {w['code']}（修改地址等请在管理后台操作）")
                continue
            self.plan(f"仓库 {w['code']} {w['name']}（{w['state']}）")
            if self.apply:
                body = {k: v for k, v in w.items() if not k.startswith("_") and k != "draft"}
                self.a.post("/api/admin/v1/inventory/warehouses", body)
                self.created += 1
        if "OAK1" in existing and existing["OAK1"].get("city") == "Oakland":
            print("  [WARN]   迁移种子的占位仓 OAK1（Oakland）仍在：生产上线前改为真实默认仓或停用（docs/runbook/data-init.md）")


    # ------------------------------------------------------------ 营销活动（满额包邮，变更 iteration-5 #662）

    def promotions(self, spec):
        """营销活动按 type + 名称幂等：缺失则建草稿（requestId 固定）并按 activate 上线；已存在的不覆盖，只报告差异，
        草稿 / 暂停且 activate 时上线。其他生效中的同类包邮活动打 [WARN]（报价取对买家更优者，可能盖过本活动）。"""
        print("==> 营销活动")
        for p in spec:
            rows = self.a.get(f"/api/admin/v1/promotion/promotions?type={p['type']}&size=100")["items"]
            have = next((r for r in rows if r["name"] == p["name"]), None)
            for other in rows:
                if other["name"] != p["name"] and other.get("status") in ("ACTIVE", "SCHEDULED"):
                    print(f"  [WARN]   另有生效中的 {p['type']} 活动「{other['name']}」（{other.get('status')}，门槛 "
                          f"{(other.get('freeShippingThreshold') or {}).get('amount')}）：报价取对买家更优者，可能盖过「{p['name']}」")
            if have is None:
                self.plan(f"活动 {p['type']}「{p['name']}」" + ("并上线" if p.get("activate") else "（草稿）"))
                if self.apply:
                    pid = self.a.post("/api/admin/v1/promotion/promotions", promotion_body(p))["id"]
                    self.created += 1
                    if p.get("activate"):
                        self.a.post(f"/api/admin/v1/promotion/promotions/{pid}/status", {"status": "ACTIVE"})
                continue
            problems = promotion_diff(have, p)
            if problems:
                self.diff(f"活动「{p['name']}」与初始化包不一致：{'；'.join(problems)}（不覆盖，请在营销中心核对）")
            elif p.get("activate") and have.get("status") in ("DRAFT", "PAUSED"):
                self.plan(f"活动「{p['name']}」{have['status']} → ACTIVE")
                if self.apply:
                    self.a.post(f"/api/admin/v1/promotion/promotions/{have['id']}/status", {"status": "ACTIVE"})
            else:
                self.same(f"活动「{p['name']}」（{have.get('status')}）")

    # ------------------------------------------------------------ 期初库存（变更 iteration-4 #405）

    def opening(self, spec):
        """期初库存：每仓一张 OPENING 调整单，服务端只允许一次（已录入的仓只比对、不重复提交）。
        行可用 offerId 或 sellerSku（经库存列表按 sellerSku 精确匹配解析）；quantity 为加到可售的件数（可为 0：只给已在库数量定价），
        unitCost 为单位成本（含入库运费分摊）。结算记 借 INVENTORY_ASSET 贷 OPENING_BALANCE_EQUITY。"""
        print("==> 期初库存")
        whs = {w["code"]: w for w in self.a.get("/api/admin/v1/inventory/warehouses")}
        recorded = {r["warehouseId"]: r for r in self.a.get("/api/admin/v1/inventory/opening-balance")}
        for entry in spec.get("warehouses", []):
            code = entry["warehouseCode"]
            if entry.get("draft"):
                print(f"  [SKIP]   仓库 {code} 期初库存：draft（{entry.get('_todo', '待财务提供盘点数量与成本')}）")
                continue
            wh = whs.get(code)
            if wh is None:
                raise InitError(f"期初库存：仓库 {code} 不存在（先建仓）")
            lines = [self._opening_line(code, ln) for ln in entry["lines"]]
            have = recorded.get(wh["warehouseId"])
            if have is not None:
                got = sorted((i["offerId"], f"{float(i['quantity']):g}", f"{float(i['unitCost']):.4f}") for i in have["items"])
                want = sorted((ln["offerId"], f"{float(ln['quantity']):g}", f"{float(ln['unitCost']):.4f}") for ln in lines)
                if got == want:
                    self.same(f"期初库存 {code}（{have['adjustmentNo']}）")
                else:
                    self.diff(f"期初库存 {code} 已录入（{have['adjustmentNo']}），与数据文件不同：只能录一次，差异请用盘点调整")
                continue
            value = sum(float(ln["quantity"]) * float(ln["unitCost"]) for ln in lines)
            self.plan(f"期初库存 {code}：{len(lines)} 行，合计 ${value:,.2f}")
            if self.apply:
                r = self.a.post("/api/admin/v1/inventory/opening-balance",
                                {"warehouseId": wh["warehouseId"], "lines": lines, "remark": entry.get("remark")})
                print(f"           → {r['adjustmentNo']}")
                self.created += 1

    def _opening_line(self, code, ln):
        offer = ln.get("offerId")
        if not offer:
            sku = ln.get("sellerSku")
            if not sku:
                raise InitError(f"期初库存 {code}：行缺 offerId 或 sellerSku")
            rows = self.a.get(f"/api/admin/v1/inventory/stocks?keyword={urllib.parse.quote(sku)}&size=100")["items"]
            hits = {r["offerId"] for r in rows if r.get("sellerSku") == sku}
            if len(hits) != 1:
                raise InitError(f"期初库存 {code}：sellerSku {sku} 匹配到 {len(hits)} 个 offer")
            offer = hits.pop()
        if ln.get("unitCost") in (None, ""):
            raise InitError(f"期初库存 {code}：offer {offer} 缺 unitCost")
        return {"offerId": str(offer), "quantity": str(ln.get("quantity", "0")), "unitCost": str(ln["unitCost"])}


SECTIONS = ("catalog", "freight", "warehouses", "promotions")


def parse_only(value: str) -> set[str]:
    """--only 的值：逗号分隔的部分名（catalog / freight / warehouses / promotions）；未知名报参数错误。"""
    parts = {x.strip() for x in value.split(",") if x.strip()}
    unknown = parts - set(SECTIONS)
    if not parts or unknown:
        raise argparse.ArgumentTypeError(f"未知部分 {sorted(unknown) or value!r}，可选 {','.join(SECTIONS)}")
    return parts


def _usd(v) -> dict | None:
    return None if v in (None, "") else {"amount": str(v), "currency": "USD"}


def promotion_body(p: dict) -> dict:
    """初始化包的一条活动 → 管理后台 PromotionRequest（scope 为空 = 全店）。"""
    return {"requestId": p["requestId"], "type": p["type"], "name": p["name"], "scope": p.get("scope"),
            "freeShippingThreshold": _usd(p.get("freeShippingThreshold")), "shippingMethods": p.get("shippingMethods") or [],
            "includeSalePrice": p.get("includeSalePrice", True), "startAt": p["startAt"], "endAt": p.get("endAt"),
            "budget": _usd(p.get("budget")), "bearer": p.get("bearer"), "termsVersion": p.get("termsVersion")}


def promotion_diff(have: dict, p: dict) -> list[str]:
    """已存在的活动与初始化包比较门槛、配送方式、是否含促销价、结束时间、出资方与状态（ENDED 视为不一致）。"""
    out = []
    want_th = float(p.get("freeShippingThreshold") or 0)
    got_th = float((have.get("freeShippingThreshold") or {}).get("amount") or 0)
    if f"{want_th:.2f}" != f"{got_th:.2f}":
        out.append(f"门槛 {got_th:.2f}，包内 {want_th:.2f}")
    if sorted(have.get("shippingMethods") or []) != sorted(p.get("shippingMethods") or []):
        out.append(f"配送方式 {have.get('shippingMethods')}，包内 {p.get('shippingMethods')}")
    if bool(have.get("includeSalePrice", True)) != bool(p.get("includeSalePrice", True)):
        out.append("是否含促销价不同")
    if (have.get("endAt") is None) != (p.get("endAt") is None):
        out.append(f"结束时间 {have.get('endAt')}，包内 {p.get('endAt')}")
    if p.get("bearer") and have.get("bearer") != p["bearer"]:
        out.append(f"出资方 {have.get('bearer')}，包内 {p['bearer']}")
    if have.get("status") == "ENDED":
        out.append("已结束")
    return out


def run_config_sql(container: str, apply: bool):
    print("==> 运行参数与功能开关（deploy/init/config.sql）")
    sql = (REPO / "deploy/init/config.sql").read_text()
    if not apply:
        print(f"  [PLAN]   经 docker exec {container} 执行 config.sql（INSERT IGNORE；上线即开的开关只改从未动过的行）")
        return
    env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD", "shop")}
    out = subprocess.run(["docker", "exec", "-i", "-e", "MYSQL_PWD", container, "mysql", "-ushop", "-t", "shop"],
                         input=sql, capture_output=True, text=True, env=env, check=False)
    if out.returncode != 0:
        raise InitError(f"config.sql 执行失败：{out.stderr.strip()[:300]}")
    print(out.stdout)


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--admin", required=True, help="管理后台地址（经网关，如 http://localhost:9001）")
    p.add_argument("--admin-email", default=os.environ.get("INIT_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--apply", action="store_true", help="写入（缺省只预演）")
    p.add_argument("--update", action="store_true", help="与 --apply 同用：已存在但不一致的类目税码、运费模板、前台绑定改为包内值")
    p.add_argument("--data-dir", default=str(REPO / "deploy/init"))
    p.add_argument("--config-sql-container", help="compose 部署的 MySQL 容器名，经 docker exec 执行 config.sql")
    p.add_argument("--opening-inventory", metavar="FILE",
                   help="期初库存数据文件（如 deploy/init/opening-inventory.json）；每仓只能录入一次，先预演核对")
    p.add_argument("--only", type=parse_only, default=set(SECTIONS),
                   help=f"只执行这些部分（逗号分隔：{','.join(SECTIONS)}），如 dev 上只建包邮活动：--only promotions")
    args = p.parse_args()

    data = Path(args.data_dir)
    catalog = json.loads((data / "catalog.json").read_text())
    fulfillment = json.loads((data / "fulfillment.json").read_text())
    promotion_file = data / "promotion.json"
    promotion = json.loads(promotion_file.read_text()) if promotion_file.exists() else {"promotions": []}

    admin = Admin(args.admin)
    password = os.environ.get("INIT_ADMIN_PASSWORD") or getpass.getpass("管理员密码：")
    secret = os.environ.get("INIT_ADMIN_TOTP_SECRET")
    code = totp(secret) if secret else (os.environ.get("INIT_ADMIN_TOTP") or input("TOTP 验证码："))
    status, r = admin.request("POST", "/api/admin/v1/auth/login",
                              {"email": args.admin_email, "password": password, "totp": code}, check=False)
    if not 200 <= status < 300 or (r or {}).get("status") == "MFA_ENROLL_REQUIRED":
        print(f"管理员登录失败：{status} {(r or {}).get('code') or (r or {}).get('status')}", file=sys.stderr)
        return 1

    init = Init(args, admin)
    try:
        if "catalog" in args.only:
            attr_ids = init.attributes(catalog["attributes"])
            paths = init.categories(catalog["categories"], catalog["defaults"], attr_ids)
            init.frontend(catalog.get("frontendCategories", []), paths)
        if "freight" in args.only:
            init.freight(fulfillment["freightTemplates"])
        if "warehouses" in args.only:
            init.warehouses(fulfillment["warehouses"])
        if "promotions" in args.only:
            init.promotions(promotion.get("promotions", []))
        if args.opening_inventory:
            init.opening(json.loads(Path(args.opening_inventory).read_text()))
        if args.config_sql_container:
            run_config_sql(args.config_sql_container, args.apply)
        else:
            print("==> config.sql 未执行：用 --config-sql-container 或由 DBA 执行 deploy/init/config.sql")
    except InitError as e:
        print(f"失败：{e}", file=sys.stderr)
        return 1
    verb = "已创建" if args.apply else "将创建"
    print(f"\n完成：{verb} {len(init.planned) if not args.apply else init.created} 项，差异 {len(init.diffs)} 项"
          + ("" if args.apply else "（预演，未写入；确认后加 --apply）"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
