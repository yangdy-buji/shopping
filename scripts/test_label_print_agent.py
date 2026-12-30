#!/usr/bin/env python3
"""scripts/print-agent/label-print-agent.sh（面单打印助手，cn-#165）的自测。

接口用本地 HTTP 桩，lp / lpstat / cancel 用桩：不连站点，不打印。用法：python3 -m unittest discover -s scripts -p 'test_*.py'
"""
from __future__ import annotations

import http.server
import json
import os
import pathlib
import shutil
import subprocess
import tempfile
import threading
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "print-agent" / "label-print-agent.sh"
KEY = "yy_test_key"

STUBS = {
    "lp": '#!/bin/bash\necho "$*" >> "$STUB/lp.log"\n[ -e "$STUB/no-printer" ] && { echo "lp: error" >&2; exit 1; }\necho "request id is N41-7 (1 file(s))"\n',
    "lpstat": '#!/bin/bash\n[ -e "$STUB/stuck" ] && echo "N41-7 jack 1024 Wed"\nexit 0\n',
    "cancel": '#!/bin/bash\necho "$*" >> "$STUB/cancel.log"\n',
    "osascript": "#!/bin/bash\nexit 0\n",
}


class PrintAgentTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        for name, text in STUBS.items():
            (self.bin / name).write_text(text)
            (self.bin / name).chmod(0o755)
        self.jobs: list[str] = []
        self.calls: list[str] = []
        self.claim_status = 200
        self.printed_status = 204
        case = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def answer(self, status: int, body: bytes = b""):
                self.send_response(status)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def handle_any(self):
                path = self.path.removeprefix("/open/print/v1")
                case.calls.append(f"{self.command} {path}")
                if self.headers.get("Authorization") != f"Bearer {KEY}":
                    return self.answer(401)
                if path == "/claim":
                    if case.claim_status != 200:
                        return self.answer(case.claim_status)
                    if not case.jobs:
                        return self.answer(204)
                    return self.answer(200, json.dumps({"packageNo": case.jobs.pop(0), "deliveryNo": "DL1"}).encode())
                if self.command == "GET":
                    return self.answer(200, b"%PDF-1.4 label")
                return self.answer(case.printed_status if path.endswith("/printed") else 204)

            do_GET = do_POST = handle_any

            def log_message(self, *args):
                pass

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def run_agent(self, key: str = KEY) -> str:
        env = {
            "PATH": f"{self.bin}:{os.environ['PATH']}",
            "HOME": str(self.tmp),
            "STUB": str(self.tmp),
            "NO_PROXY": "127.0.0.1",
            "PRINT_BASE_URL": f"http://127.0.0.1:{self.server.server_port}",
            "PRINT_PRINTER": "N41",
            "PRINT_API_KEY": key,
            "PRINT_AGENT_STATE": str(self.tmp / "state"),
            "PRINT_WAIT": "0",
            "PRINT_ONCE": "1",
        }
        r = subprocess.run(["bash", str(SCRIPT)], env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertNotIn(KEY, r.stdout + r.stderr)
        return r.stdout

    def lp_log(self) -> list[str]:
        f = self.tmp / "lp.log"
        return f.read_text().splitlines() if f.exists() else []

    def test_prints_every_waiting_label_and_reports(self):
        self.jobs = ["PK1", "PK2"]
        self.run_agent()
        self.assertEqual(len(self.lp_log()), 2)
        self.assertIn("-d N41 -o media=Custom.76x130mm -t PK1", self.lp_log()[0])
        self.assertIn("POST /labels/PK1/printed", self.calls)
        self.assertIn("POST /labels/PK2/printed", self.calls)
        self.assertEqual(list((self.tmp / "state" / "unreported").iterdir()), [])

    def test_reports_later_instead_of_printing_again(self):
        self.jobs = ["PK1"]
        self.printed_status = 503
        self.run_agent()
        self.printed_status = 204
        self.calls.clear()
        self.run_agent()
        self.assertEqual(self.calls[0], "POST /labels/PK1/printed")
        self.assertEqual(len(self.lp_log()), 1)

    def test_stuck_job_is_cancelled_and_reported_failed(self):
        self.jobs = ["PK1"]
        (self.tmp / "stuck").touch()
        self.run_agent()
        self.assertEqual((self.tmp / "cancel.log").read_text().strip(), "N41-7")
        self.assertIn("POST /labels/PK1/failed", self.calls)
        self.assertNotIn("POST /labels/PK1/printed", self.calls)

    def test_printer_error_is_reported_failed(self):
        self.jobs = ["PK1"]
        (self.tmp / "no-printer").touch()
        self.run_agent()
        self.assertIn("POST /labels/PK1/failed", self.calls)

    def test_bad_key_prints_nothing(self):
        self.jobs = ["PK1"]
        self.assertIn("API Key 无效", self.run_agent(key="wrong"))
        self.assertEqual(self.lp_log(), [])


if __name__ == "__main__":
    unittest.main()
