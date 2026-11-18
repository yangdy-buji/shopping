#!/usr/bin/env python3
"""客服工具 webhook 演示（平台 SPI 计划 M2）。只用于 dev（compose 项目 shop），不登录、不受 OTP 限频。

验证客服工具迁成接入包（support-stub）后，入站 webhook 的新旧两条路径、验签与收件箱去重，以及 cs 建单后经接入包回写工单号：
  1. 镜像里有接入包目录 /app/plugins/support-stub-*，web 启动日志里该包 active；
  2. 按 x-support-timestamp / x-support-signature 规则自签 ticket.created 投到旧路径 /webhooks/support/stub → 200 PUBLISHED；
     自签 message.created 投到新路径 /webhooks/support/stub/support-stub → 200 PUBLISHED；
  3. 两条事件交叉重投（ticket.created → 新路径、message.created → 旧路径）→ 200 DUPLICATE；
  4. 错签名的请求在两条路径上都是 400（CHANNEL_OPEN_SIGNATURE_INVALID）；连接不存在 400；
  5. open_webhook_inbox 中本次两个事件 id 各一行（共 2 行，provider = STUB），错签名的不落库；
  6. cs 按会话建 CHAT 工单并绑定（cs_external_binding.provider = STUB），回写工单号经接入包，support_tool_call_log 记 UPDATE_FIELDS / STUBBED；
  7. 收尾：投 ticket.closed 结案（测试卫生，E15）。

共享密钥从 dev 的 secrets 文件读取（SUPPORT_TOOL_STUB_SECRET，不打印、不写日志）；数据库只读（docker exec shop-mysql-1）。
用法：scripts/demo/e2e/support_webhook.py [--secrets-file ~/.config/yuanyuan/dev.secrets] [--base http://localhost:8000]
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

PROJECT = "shop"
CONNECTION = "support-stub"


class DemoError(Exception):
    pass


class Demo:
    def __init__(self, args):
        self.base = args.base.rstrip("/")
        self.secret = self.read_secret(Path(args.secrets_file).expanduser())
        self.passed = 0
        self.failed: list[str] = []

    # ------------------------------------------------ 工具

    @staticmethod
    def read_secret(path: Path) -> str:
        if not path.is_file():
            raise DemoError(f"secrets 文件不存在：{path}")
        for line in path.read_text().splitlines():
            if line.startswith("SUPPORT_TOOL_STUB_SECRET="):
                value = line.split("=", 1)[1].strip().strip('"').strip("'")
                if value:
                    return value
        raise DemoError("secrets 文件里没有 SUPPORT_TOOL_STUB_SECRET")

    def check(self, name: str, ok: bool, detail: str = ""):
        if ok:
            self.passed += 1
            print(f"  [通过] {name}")
        else:
            self.failed.append(name)
            print(f"  [失败] {name}{('：' + detail) if detail else ''}")

    def sign(self, ts: str, body: str) -> str:
        return hmac.new(self.secret.encode(), f"{ts}.{body}".encode(), hashlib.sha256).hexdigest()

    def post(self, path: str, body: str, signature: str | None = None) -> tuple[int, dict]:
        ts = str(int(time.time()))
        req = urllib.request.Request(
            self.base + path,
            data=body.encode(),
            method="POST",
            headers={
                "Content-Type": "application/json",
                "X-Support-Timestamp": ts,
                "X-Support-Signature": signature if signature is not None else self.sign(ts, body),
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return r.status, json.loads(r.read().decode() or "{}")
        except urllib.error.HTTPError as e:
            raw = e.read().decode()
            try:
                return e.code, json.loads(raw or "{}")
            except json.JSONDecodeError:
                return e.code, {"raw": raw[:200]}

    @staticmethod
    def q(value: str) -> str:
        if not re.fullmatch(r"[A-Za-z0-9._:-]+", value):
            raise DemoError(f"unexpected identifier: {value[:40]}")
        return value

    def sql(self, statement: str) -> list[list[str]]:
        if not statement.lstrip().upper().startswith("SELECT"):
            raise DemoError("read-only")
        env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD", "shop")}
        cmd = ["docker", "exec", "-e", "MYSQL_PWD", f"{PROJECT}-mysql-1", "mysql", "-ushop", "-N", "-B", "shop", "-e", statement]
        out = subprocess.run(cmd, capture_output=True, text=True, check=False, env=env)
        if out.returncode != 0:
            raise DemoError(f"查询 {PROJECT}-mysql-1 失败：{out.stderr.strip()[:200]}")
        return [line.split("\t") for line in out.stdout.splitlines() if line]

    def wait(self, fn, seconds: int, what: str):
        deadline = time.time() + seconds
        while time.time() < deadline:
            v = fn()
            if v:
                return v
            time.sleep(1)
        raise DemoError(f"等待超时：{what}")

    @staticmethod
    def status(resp: dict) -> str | None:
        data = resp.get("data") if isinstance(resp.get("data"), dict) else resp
        return data.get("status")

    @staticmethod
    def code(resp: dict) -> str | None:
        err = resp.get("error") if isinstance(resp.get("error"), dict) else resp
        return err.get("code")

    # ------------------------------------------------ 步骤

    def preflight(self):
        print("== 1. 接入包在镜像里且已加载")
        out = subprocess.run(["docker", "exec", f"{PROJECT}-web-1", "sh", "-c", "ls -d /app/plugins/support-stub-*"],
                             capture_output=True, text=True, check=False)
        self.check("镜像里有 /app/plugins/support-stub-*", out.returncode == 0 and "support-stub-" in out.stdout,
                   out.stderr.strip()[:120])
        logs = subprocess.run(["docker", "logs", f"{PROJECT}-web-1"], capture_output=True, text=True, check=False)
        text = logs.stdout + logs.stderr
        self.check("web 启动日志：SPI package support-stub active",
                   re.search(r"SPI package support-stub\b.*active", text, re.IGNORECASE) is not None)

    def run(self):
        run_id = uuid.uuid4().hex[:12]
        ticket = f"T-M2-{run_id}"
        evt_created = f"evt-m2-created-{run_id}"
        evt_message = f"evt-m2-message-{run_id}"
        created = json.dumps({"id": evt_created, "type": "ticket.created",
                              "ticket": {"id": ticket}}, separators=(",", ":"))
        message = json.dumps({"id": evt_message, "type": "message.created", "ticket": {"id": ticket},
                              "message": {"id": "m1", "from_agent": True}}, separators=(",", ":"))
        new_path = f"/webhooks/support/stub/{CONNECTION}"
        old_path = "/webhooks/support/stub"

        print("== 2. 新旧两条路径各投一条")
        st, body = self.post(old_path, created)
        self.check("ticket.created → 旧路径 200 PUBLISHED", st == 200 and self.status(body) == "PUBLISHED", f"{st} {body}")
        st, body = self.post(new_path, message)
        self.check("message.created → 新路径 200 PUBLISHED", st == 200 and self.status(body) == "PUBLISHED", f"{st} {body}")

        print("== 3. 交叉重投去重")
        st, body = self.post(new_path, created)
        self.check("ticket.created 重投新路径 → DUPLICATE", st == 200 and self.status(body) == "DUPLICATE", f"{st} {body}")
        st, body = self.post(old_path, message)
        self.check("message.created 重投旧路径 → DUPLICATE", st == 200 and self.status(body) == "DUPLICATE", f"{st} {body}")

        print("== 4. 错签名与不存在的连接")
        bad_evt = f"evt-m2-bad-{run_id}"
        bad = json.dumps({"id": bad_evt, "type": "ticket.created", "ticket": {"id": ticket}}, separators=(",", ":"))
        for path in (new_path, old_path):
            st, body = self.post(path, bad, signature="0" * 64)
            self.check(f"错签名 → {path} 400 CHANNEL_OPEN_SIGNATURE_INVALID",
                       st == 400 and self.code(body) == "CHANNEL_OPEN_SIGNATURE_INVALID", f"{st} {body}")
        st, body = self.post("/webhooks/support/stub/no-such-connection", bad)
        self.check("连接不存在 → 400", st == 400 and self.code(body) == "CHANNEL_OPEN_SIGNATURE_INVALID", f"{st} {body}")

        print("== 5. 收件箱")
        rows = self.sql("SELECT channel_event_id, provider, status FROM open_webhook_inbox WHERE channel_event_id IN "
                        f"('{self.q(evt_created)}', '{self.q(evt_message)}', '{self.q(bad_evt)}') ORDER BY channel_event_id")
        self.check("本次两个事件各一行（共 2 行），provider = STUB、PUBLISHED，错签名不落库",
                   sorted(r[0] for r in rows) == sorted([evt_created, evt_message])
                   and all(r[1] == "STUB" and r[2] == "PUBLISHED" for r in rows), str(rows))

        print("== 6. cs 建单并经接入包回写工单号")
        case_no = self.wait(lambda: (self.sql("SELECT case_no FROM cs_external_binding WHERE provider = 'STUB' "
                                              f"AND external_ticket_id = '{self.q(ticket)}'") or [[None]])[0][0],
                            60, "cs 绑定工单")
        self.check("cs_external_binding 绑定（provider = STUB）", bool(case_no))
        log_rows = self.wait(lambda: self.sql("SELECT result FROM support_tool_call_log WHERE provider = 'STUB' AND "
                                              f"ticket_id = '{self.q(ticket)}' AND operation = 'UPDATE_FIELDS'"),
                             60, "回写工单号")
        self.check("support_tool_call_log 记 UPDATE_FIELDS / STUBBED", all(r[0] == "STUBBED" for r in log_rows), str(log_rows))

        print("== 7. 收尾：结案（测试卫生）")
        closed = json.dumps({"id": f"evt-m2-closed-{run_id}", "type": "ticket.closed", "ticket": {"id": ticket}},
                            separators=(",", ":"))
        st, body = self.post(new_path, closed)
        self.check("ticket.closed → 200 PUBLISHED", st == 200 and self.status(body) == "PUBLISHED", f"{st} {body}")
        status = self.wait(lambda: (self.sql(f"SELECT status FROM cs_case WHERE case_no = '{self.q(case_no)}'") or [[None]])[0][0]
                           in ("RESOLVED", "CLOSED") and "ok", 60, "工单结案")
        self.check("工单已结案", status == "ok")


def main() -> int:
    p = argparse.ArgumentParser(description="客服工具 webhook 演示（平台 SPI 计划 M2，只用于 dev）")
    p.add_argument("--secrets-file", default=str(Path.home() / ".config" / "yuanyuan" / "dev.secrets"))
    p.add_argument("--base", default="http://localhost:8000")
    args = p.parse_args()
    try:
        demo = Demo(args)
        demo.preflight()
        demo.run()
    except DemoError as e:
        print(f"中止：{e}")
        return 2
    total = demo.passed + len(demo.failed)
    print(f"\n结果：{demo.passed} / {total} 通过" + (f"；失败：{', '.join(demo.failed)}" if demo.failed else ""))
    return 0 if not demo.failed else 1


if __name__ == "__main__":
    sys.exit(main())
