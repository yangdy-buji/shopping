"""BL-F09 线下退款双人复核（模拟通道）。

先用 `scripts/demo/e2e/payment_flows.py --only RF`（paypal-mock 注入退款失败）造一笔失败退款，再：
  python3 -u scripts/baseline/mock_f09_offline_refund.py <失败退款单号>
财务甲登记线下退款 → 本人复核被拒 → 财务乙复核通过 → OFFLINE_DONE；两个临时财务账号收尾时停用。
"""
import argparse
import json
import sys
from pathlib import Path
REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts/baseline"))
from bl_core import Baseline  # noqa: E402
from bl_scenarios import staff_session  # noqa: E402

p = argparse.ArgumentParser(); p.add_argument("refund")
p.add_argument("--admin-email", default="admin@example.test")
p.add_argument("--totp-file", default=str(Path.home() / ".config/yuanyuan/dev-admin-totp"))
a = p.parse_args()
a.fast_label = False; a.no_record = True; a.keep_risk_counters = True
a.rehearsal_project = a.rehearsal_backend = a.rehearsal_mailpit = a.rehearsal_easypost = None
b = Baseline(a); b.scenario = "BL-F09"
b.admin_login()
R = f"/api/admin/v1/payment/refunds/{a.refund}"
try:
    d = b.admin.get(R); print("退款单:", (d.get("refund") or d).get("status"), (d.get("refund") or d).get("amount"))
    b.ok("起点为失败退款", (d.get("refund") or d).get("status") == "FAILED", (d.get("refund") or d).get("status"), "FAILED")
    f1, f2 = staff_session(b, 5, "fin1"), staff_session(b, 5, "fin2")
    st, r = f1.request("POST", R + "/offline", {"channel": "CHECK", "offlineRef": f"CHK-{b.tag}", "remark": "baseline F09"}, check=False)
    print("登记线下退款:", st, json.dumps(r)[:200])
    b.ok("财务甲登记线下退款 → OFFLINE_PENDING", st == 200 and (r.get("refund") or r).get("status") == "OFFLINE_PENDING", f"{st} {r.get('status')}", "200 OFFLINE_PENDING")
    st, r = f1.request("POST", R + "/offline/review", {"approved": True, "remark": "self"}, check=False)
    print("本人复核:", st, json.dumps(r)[:200])
    b.ok("登记人本人复核被拒", 400 <= st < 500, f"{st} {r.get('code')}", "4xx")
    st, r = f2.request("POST", R + "/offline/review", {"approved": True, "remark": "ok"}, check=False)
    print("另一人复核:", st, json.dumps(r)[:200])
    b.ok("财务乙复核通过 → OFFLINE_DONE", st == 200 and (r.get("refund") or r).get("status") == "OFFLINE_DONE", f"{st} {r.get('status')}", "200 OFFLINE_DONE")
    st, r = f2.request("POST", R + "/offline/review", {"approved": True}, check=False)
    b.ok("重复复核不再改变状态", st != 200 or (r.get("refund") or r).get("status") == "OFFLINE_DONE", f"{st} {r.get('status') or r.get('code')}")
    cnt = b.admin.get("/api/admin/v1/payment/ops-counts")
    print("运营计数:", cnt)
finally:
    for name, fn in reversed(b.restore):
        try: fn(); print("收尾:", name)
        except Exception as e: print("收尾失败", name, e)
bad = [c for c in b.checks if not c[4]]
for c in b.checks: print(("✅" if c[4] else "❌"), c[1], "|", c[3])
print(f"结论：{len(b.checks) - len(bad)}/{len(b.checks)} 通过")
sys.exit(1 if bad else 0)
