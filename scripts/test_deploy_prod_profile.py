"""scripts/deploy-prod.sh 预检的测试：默认档输出逐字不变（golden，改动前用未改的脚本抓取）与 `--profile b2b`（B2B 部署档，
docs/runbook/b2b-site.md、设计 22 §10）。运行：python3 -m unittest scripts/test_deploy_prod_profile.py

golden（scripts/testdata/deploy_prod/*.txt）是改动前的脚本输出；日后有意修改预检文案时，用 golden_text(*run_check(...)) 重新生成并在评审里说明。
只跑 `--check`（不写 secrets、不启动容器）；env 与 secrets 用临时文件，不碰真实的 ~/.config/yuanyuan。
"""

import base64
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "deploy-prod.sh"
GOLDEN = ROOT / "scripts" / "testdata" / "deploy_prod"

# 假值按行拼，避免密钥扫描误报
LIVE_RETAIL = "".join(
    f"{name}={value}\n"
    for name, value in (
        ("STRIPE_API_KEY", "sk_live_" + "abc123"),
        ("STRIPE_PUBLISHABLE_KEY", "pk_live_" + "abc123"),
        ("STRIPE_WEBHOOK_SECRET", "whsec_" + "abc123"),
        ("EASYPOST_API_KEY", "EZAK" + "abc123"),
        ("EASYPOST_WEBHOOK_SECRET", "0123456789" * 2),
    )
)
COMMON = """\
BOOTSTRAP_ADMIN_EMAIL=ops@voyageseekllc.com
MAIL_HOST=email-smtp.us-west-2.amazonaws.com
MAIL_USERNAME=smtp-user
MAIL_PASSWORD=smtp-pass
SHOP_DATA_KEY=ZGF0YWtleQ==
SHOP_HMAC_KEY=aG1hY2tleQ==
DB_PASSWORD=dbpass
DB_ROOT_PASSWORD=rootpass
REPORT_DB_PASSWORD=reportpass
MINIO_ROOT_USER=minio-user
MINIO_ROOT_PASSWORD=minio-pass
SUPPORT_TOOL_STUB_SECRET=a
BUYER_REVALIDATE_SECRET=b
GROWTH_RENDER_KEY=c
BOOTSTRAP_ADMIN_PASSWORD=d
"""
B2B_KEYS = """\
B2B_SITE_S3_ENDPOINT=https://acct.r2.cloudflarestorage.com
B2B_SITE_S3_ACCESS_KEY=r2key
B2B_SITE_S3_SECRET_KEY=r2secret
SITE_DEPLOY_HOOK_VOYAGESEEK=https://api.cloudflare.com/client/v4/pages/webhooks/deploy_hooks/x
B2B_EDGE_KEYS=""" + "e" * 32 + "," + "f" * 32 + """
TURNSTILE_SITE_KEY=0x4AAAAAAAsite
TURNSTILE_SECRET_KEY=0x4AAAAAAAsecret
B2B_MAIL_HOST=email-smtp.us-west-2.amazonaws.com
B2B_MAIL_USERNAME=b2b-smtp-user
B2B_MAIL_PASSWORD=b2b-smtp-pass
"""

# 线上配置异地备份已配好（scripts/test_config_backup.py 单独测未配置时的预检），让本文件的输出不受影响；
# 数据库备份上传与外部心跳同理（只产生 [WARN]，稳定性评估 2026-12-19）
BACKUP_CONFIGURED = (
    "\nCONFIG_BACKUP_UPLOAD_CMD=true\nCONFIG_BACKUP_RECIPIENTS=scripts/testdata/config_backup/recipients.txt\n"
    "BACKUP_UPLOAD_CMD=true\nALERT_HEARTBEAT_URL=https://heartbeat.invalid/ping\n"
)


def run_check(env_src, secrets, extra_args=(), env_overrides=""):
    """用 env_src（仓库里的 env 文件）生成临时 env（TLS 在网关前终止）和 secrets，跑 --check；返回 (退出码, stdout, stderr)，路径已归一。"""
    with tempfile.TemporaryDirectory(prefix="deploy-prod-test-") as tmp:
        tmp = os.path.realpath(tmp)
        text = (ROOT / env_src).read_text()
        text = re.sub(r"^GATEWAY_TLS_DIR=.*$", "GATEWAY_TLS_DIR=", text, flags=re.M)
        (Path(tmp) / "extra-compose.yaml").write_text("services:\n  fake-mock:\n    image: busybox\n")
        text += BACKUP_CONFIGURED + "\nGATEWAY_TLS_OFFLOAD=1\nGATEWAY_DOMAIN_BIND=127.0.0.1\n" + env_overrides.replace("{TMP}", tmp)
        env_file = Path(tmp) / "test.env"
        env_file.write_text(text)
        sdir = Path(tmp) / "secrets"
        sdir.mkdir()
        (sdir / "prod.secrets").write_text(secrets)
        env = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": tmp,
            "PROD_ENV_FILE": str(env_file), "SHOP_SECRETS_DIR": str(sdir),
        }
        env["DOCKER_CONFIG"] = os.environ.get("DOCKER_CONFIG", os.path.expanduser("~/.docker"))  # compose 插件在真实 HOME 下
        for k in ("DOCKER_HOST", "DOCKER_CONTEXT"):
            if k in os.environ:
                env[k] = os.environ[k]
        p = subprocess.run([str(SCRIPT), "--check", *extra_args], cwd=ROOT, env=env, capture_output=True, text=True, check=False)
        return p.returncode, p.stdout.replace(tmp, "<TMP>"), p.stderr.replace(tmp, "<TMP>")


def golden_text(rc, out, err):
    return f"rc={rc}\n--- stdout\n{out}--- stderr\n{err}"


class DefaultProfileUnchangedTest(unittest.TestCase):
    """默认档（零售）的预检输出与改动前逐字相同。"""

    def check_golden(self, name, secrets):
        got = golden_text(*run_check("deploy/env/prod.env", secrets))
        want = (GOLDEN / f"{name}.txt").read_text()
        self.assertEqual(got, want)

    def test_empty_secrets_lists_retail_gaps(self):
        self.check_golden("empty_secrets", "")

    def test_full_retail_secrets_pass(self):
        self.check_golden("full_retail", COMMON + LIVE_RETAIL)

    def test_test_keys_rejected(self):
        self.check_golden("test_keys", COMMON + LIVE_RETAIL.replace("sk_live_", "sk_test_").replace("EZAK", "EZTK"))


B2B_ENV = "deploy/env/prod-b2b.env"
B2B_OK = COMMON + B2B_KEYS


def check_b2b(secrets, env_overrides=""):
    return run_check(B2B_ENV, secrets, ["--profile", "b2b"], env_overrides)


def make_cert(directory, hosts):
    """自签证书，SAN 只含 hosts；LibreSSL 不支持 -addext 时返回 False。"""
    r = subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "90", "-subj", "/CN=test",
                        "-addext", "subjectAltName=" + ",".join("DNS:" + h for h in hosts),
                        "-keyout", f"{directory}/privkey.pem", "-out", f"{directory}/fullchain.pem"], capture_output=True, text=True, check=False)
    return r.returncode == 0


class B2bProfileTest(unittest.TestCase):
    def test_passes_without_stripe_and_easypost(self):
        rc, out, err = check_b2b(B2B_OK)
        self.assertEqual(rc, 0, out + err)
        self.assertIn("预检通过", out)
        self.assertNotIn("STRIPE", err)

    def test_missing_r2_credentials_fail_and_are_named(self):
        for key in ("B2B_SITE_S3_ENDPOINT", "B2B_SITE_S3_ACCESS_KEY", "B2B_SITE_S3_SECRET_KEY", "SITE_DEPLOY_HOOK_VOYAGESEEK"):
            secrets = "".join(l + "\n" for l in B2B_OK.splitlines() if not l.startswith(key + "="))
            rc, out, err = check_b2b(secrets)
            self.assertEqual(rc, 3, f"{key}: {out}{err}")
            self.assertIn(key, err)

    def test_still_requires_mail_and_admin_email(self):
        for key in ("MAIL_HOST", "MAIL_USERNAME", "MAIL_PASSWORD", "BOOTSTRAP_ADMIN_EMAIL"):
            secrets = "".join(l + "\n" for l in B2B_OK.splitlines() if not l.startswith(key + "="))
            rc, _, err = check_b2b(secrets)
            self.assertEqual(rc, 3, key)
            self.assertIn(key, err)

    def test_internal_keys_still_checked_in_deploy_mode_list(self):
        # --check 把内部随机密钥缺失记为提示（首次部署时生成），与默认档一致
        rc, out, _ = check_b2b("".join(l + "\n" for l in B2B_OK.splitlines() if not l.startswith("SHOP_DATA_KEY=")))
        self.assertEqual(rc, 0)
        self.assertIn("SHOP_DATA_KEY", out)

    def test_s3_prefix_must_be_prod(self):
        rc, _, err = check_b2b(B2B_OK, "B2B_SITE_S3_PREFIX=staging/\n")
        self.assertEqual(rc, 3)
        self.assertIn("B2B_SITE_S3_PREFIX", err)

    def test_address_verifier_must_be_stub(self):
        rc, _, err = check_b2b(B2B_OK, "ADDRESS_VERIFIER=easypost\n")
        self.assertEqual(rc, 3)
        self.assertIn("ADDRESS_VERIFIER", err)

    def test_mock_url_in_rendered_config_fails(self):
        rc, _, err = check_b2b(B2B_OK, "STRIPE_BASE_URL=http://stripe-mock:12111\n")
        self.assertEqual(rc, 3)
        self.assertIn("stripe-mock", err)

    def test_mock_service_in_rendered_config_fails(self):
        rc, _, err = check_b2b(B2B_OK, "COMPOSE_FILE=compose.yaml:deploy/compose.prod.yaml:{TMP}/extra-compose.yaml\n")
        self.assertEqual(rc, 3)
        self.assertIn("fake-mock", err)

    def test_b2b_api_requirements_are_demanded_and_named(self):
        for key in ("B2B_EDGE_KEYS", "TURNSTILE_SITE_KEY", "TURNSTILE_SECRET_KEY", "B2B_MAIL_HOST", "B2B_MAIL_USERNAME", "B2B_MAIL_PASSWORD"):
            secrets = "".join(l + "\n" for l in B2B_OK.splitlines() if not l.startswith(key + "="))
            rc, out, err = check_b2b(secrets)
            self.assertEqual(rc, 3, f"{key}: {out}{err}")
            self.assertIn(key, err)

    def test_xs_mail_connection_demands_nacos_credentials_instead_of_b2b_smtp(self):
        """b2b-#40：B2B_MAIL_CONNECTION=xs-b2b 时不要 B2B_MAIL_*，改要 XS_NACOS_*。"""
        no_smtp = "".join(l + "\n" for l in B2B_OK.splitlines() if not l.startswith("B2B_MAIL_"))
        nacos = ("XS_NACOS_SERVER_ADDR=192.0.2.25:8848\nXS_NACOS_USERNAME=shop\nXS_NACOS_PASSWORD=" + "n" * 12
                 + "\nXS_NACOS_NAMESPACE=staging\n")
        with tempfile.TemporaryDirectory(prefix="sar-") as sar:
            os.makedirs(f"{sar}/lib")
            os.makedirs(f"{sar}/plugins/plugin-light-rpc")
            xs = f"B2B_MAIL_CONNECTION=xs-b2b\nPANDORA_SAR_SOURCE={sar}\n"
            rc, out, err = check_b2b(no_smtp + nacos, xs)
            self.assertEqual(rc, 0, out + err)
            for key in ("XS_NACOS_SERVER_ADDR", "XS_NACOS_USERNAME", "XS_NACOS_PASSWORD", "XS_NACOS_NAMESPACE"):
                secrets = "".join(l + "\n" for l in (no_smtp + nacos).splitlines() if not l.startswith(key + "="))
                rc, out, err = check_b2b(secrets, xs)
                self.assertEqual(rc, 3, f"{key}: {out}{err}")
                self.assertIn(key, err)
                self.assertNotIn("B2B_MAIL_HOST", err)
        # SAR 来源不在（评审 M3）：拒绝部署
        rc, out, err = check_b2b(no_smtp + nacos, "B2B_MAIL_CONNECTION=xs-b2b\nPANDORA_SAR_SOURCE=/nonexistent/mw.sar\n")
        self.assertEqual(rc, 3, out + err)
        self.assertIn("PANDORA_SAR_SOURCE", err)

    def test_b2b_env_values_are_checked(self):
        for over, key in (("TURNSTILE_ENABLED=false\n", "TURNSTILE_ENABLED"), ("B2B_ALLOWED_ORIGINS=\n", "B2B_ALLOWED_ORIGINS"),
                          ("B2B_ALLOWED_ORIGINS=http://voyageseekllc.com\n", "B2B_ALLOWED_ORIGINS"), ("B2B_MAIL_FROM=\n", "B2B_MAIL_FROM")):
            rc, out, err = check_b2b(B2B_OK, over)
            self.assertEqual(rc, 3, f"{over}: {out}{err}")
            self.assertIn(key, err)

    def test_edge_keys_need_32_chars_each_and_at_most_two(self):
        for bad in ("short", "e" * 31, ",".join(["e" * 32] * 3), "e" * 32 + ",short"):
            secrets = B2B_OK.replace("B2B_EDGE_KEYS=" + "e" * 32 + "," + "f" * 32, "B2B_EDGE_KEYS=" + bad)
            rc, _, err = check_b2b(secrets)
            self.assertEqual(rc, 3, bad)
            self.assertIn("B2B_EDGE_KEYS", err)
        # 单把密钥（没有在轮换）也合法
        rc, out, err = check_b2b(B2B_OK.replace("," + "f" * 32, ""))
        self.assertEqual(rc, 0, out + err)

    def test_default_profile_does_not_demand_b2b_api_settings(self):
        rc, _, err = run_check("deploy/env/prod.env", COMMON + LIVE_RETAIL)
        self.assertEqual(rc, 0, err)
        for key in ("B2B_EDGE_KEYS", "TURNSTILE", "B2B_MAIL"):
            self.assertNotIn(key, err)

    def test_certificate_needs_admin_b2b_api_and_media(self):
        with tempfile.TemporaryDirectory(prefix="b2b-cert-") as d:
            if not make_cert(d, ["admin.vsgoods.com", "b2b-api.vsgoods.com", "media.vsgoods.com"]):
                self.skipTest("openssl 不支持 -addext")
            if "-checkhost" not in subprocess.run(["openssl", "x509", "-help"], capture_output=True, text=True).stderr:
                self.skipTest("openssl 不支持 -checkhost")
            over = f"GATEWAY_TLS_DIR={d}\nGATEWAY_TLS_OFFLOAD=0\n"
            rc, out, err = check_b2b(B2B_OK, over)
            self.assertEqual(rc, 0, out + err)
            rc, _, err = run_check("deploy/env/prod.env", COMMON + LIVE_RETAIL, [], over)
            self.assertEqual(rc, 3)  # 默认档仍要求覆盖全部主机名
            self.assertIn("证书不包含主机名 www.vsgoods.com", err)
        # 少了 b2b-api 主机名的证书：B2B 档拒绝
        with tempfile.TemporaryDirectory(prefix="b2b-cert-") as d:
            make_cert(d, ["admin.vsgoods.com", "media.vsgoods.com"])
            rc, _, err = check_b2b(B2B_OK, f"GATEWAY_TLS_DIR={d}\nGATEWAY_TLS_OFFLOAD=0\n")
            self.assertEqual(rc, 3)
            self.assertIn("证书不包含主机名 b2b-api.vsgoods.com", err)

    def test_localhost_mock_port_in_rendered_config_fails(self):
        rc, _, err = check_b2b(B2B_OK, "AYRSHARE_CONNECT_URL=http://localhost:12118/connect\n")
        self.assertEqual(rc, 3)
        self.assertIn("localhost:12118", err)

    def test_unknown_profile_is_usage_error(self):
        rc, _, err = run_check(B2B_ENV, B2B_OK, ["--profile", "nope"])
        self.assertEqual(rc, 2)
        self.assertIn("nope", err)

    def test_default_profile_still_demands_stripe_with_b2b_secrets(self):
        rc, _, err = run_check("deploy/env/prod.env", B2B_OK)
        self.assertEqual(rc, 3)
        self.assertIn("STRIPE_API_KEY", err)


class B2bEnvFileTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.b2b = parse_env(ROOT / B2B_ENV)
        cls.prod = parse_env(ROOT / "deploy/env/prod.env")

    def test_no_secrets_in_file(self):
        text = (ROOT / B2B_ENV).read_text()
        self.assertNotRegex(text, r"(sk|rk|pk)_(live|test)_[A-Za-z0-9]+|whsec_|EZ[AT]K[A-Za-z0-9]|AKIA[A-Z0-9]{8}")
        for k in ("B2B_SITE_S3_ACCESS_KEY", "B2B_SITE_S3_SECRET_KEY", "SITE_DEPLOY_HOOK_VOYAGESEEK", "B2B_SITE_S3_ENDPOINT"):
            self.assertNotIn(k, self.b2b, k)

    def test_b2b_values(self):
        self.assertEqual(self.b2b["B2B_SITE_S3_PREFIX"], "prod/")
        # 正式用单独的桶（R2 令牌是桶级的）：staging 的读写令牌写不到正式内容
        self.assertEqual(self.b2b["B2B_SITE_S3_BUCKET"], "voyageseek-site-prod")
        self.assertEqual(self.b2b["B2B_SITE_URL"], "https://voyageseekllc.com")
        self.assertEqual(self.b2b["ADDRESS_VERIFIER"], "stub")
        self.assertEqual(self.b2b["STRIPE_API_KEY"], "")
        self.assertEqual(self.b2b["EASYPOST_API_KEY"], "")

    def test_no_mocks_anywhere(self):
        text = "\n".join(l for l in (ROOT / B2B_ENV).read_text().splitlines() if not l.lstrip().startswith("#"))
        self.assertNotRegex(text, r"-mock|mailpit|mock_|COMPOSE_PROFILES")
        self.assertNotIn("mocks", self.b2b.get("COMPOSE_FILE", ""))
        for k, v in self.b2b.items():
            if k.endswith(("_BASE_URL", "_HOST")):
                self.assertNotIn("mock", v, k)

    def test_same_stack_as_retail_prod(self):
        """与 prod.env 同项目、同 secrets：零售上线时在同一主机原地切回完整预检。除下面列出的有意差异外键值须一致。"""
        intended = {"ADDRESS_VERIFIER", "STRIPE_API_KEY", "EASYPOST_API_KEY", "B2B_SITE_S3_PREFIX", "B2B_SITE_S3_BUCKET", "B2B_SITE_S3_REGION",
                    "B2B_SITE_URL", "YOUTUBE_BASE_URL", "YOUTUBE_API_KEY_REF", "AYRSHARE_BASE_URL", "AYRSHARE_CONNECT_URL", "AYRSHARE_API_KEY_REF",
                    "ZERNIO_BASE_URL", "ZERNIO_API_KEY_REF"}
        for k, v in self.b2b.items():
            if k in self.prod and k not in intended:
                self.assertEqual(v, self.prod[k], k)
        for k in ("COMPOSE_PROJECT_NAME", "COMPOSE_FILE", "SHOP_ENV", "SHOP_BASE_DOMAIN", "SHOP_DOMAIN_MODE"):
            self.assertEqual(self.b2b[k], self.prod[k], k)


def parse_env(path):
    out = {}
    for line in Path(path).read_text().splitlines():
        m = re.match(r"^([A-Z][A-Z0-9_]*)=(.*)$", line)
        if m:
            out[m.group(1)] = m.group(2)
    return out


@unittest.skipUnless(subprocess.run(["docker", "compose", "version"], capture_output=True).returncode == 0 if shutil.which("docker") else False, "需要 docker compose")
class ComposeEmptyKeyTest(unittest.TestCase):
    """compose.yaml：变量已设置但为空时原样传入（`${VAR-默认}`），未设置时仍是原来的默认（dev / staging 行为不变）。"""

    def render(self, **env):
        base = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": os.environ.get("HOME", "/tmp"), "COMPOSE_PROJECT_NAME": "b2bt12-render"}
        base.update(env)
        p = subprocess.run(["docker", "compose", "--profile", "app", "config", "--format", "json"], cwd=ROOT, env=base,
                           capture_output=True, text=True, check=False)
        self.assertEqual(p.returncode, 0, p.stderr)
        import json
        return json.loads(p.stdout)["services"]["web"]["environment"]

    def test_unset_keeps_mock_defaults(self):
        e = self.render()
        self.assertEqual(e["STRIPE_API_KEY"], "sk_test_123")
        self.assertEqual(e["EASYPOST_API_KEY"], "mock_easypost_key")

    def test_set_empty_passes_through(self):
        e = self.render(STRIPE_API_KEY="", EASYPOST_API_KEY="")
        self.assertEqual(e.get("STRIPE_API_KEY", ""), "")
        self.assertEqual(e.get("EASYPOST_API_KEY", ""), "")

    def test_set_value_passes_through(self):
        e = self.render(STRIPE_API_KEY="sk_live_x", EASYPOST_API_KEY="EZAKx")
        self.assertEqual((e["STRIPE_API_KEY"], e["EASYPOST_API_KEY"]), ("sk_live_x", "EZAKx"))


CN_ENV = "deploy/env/cn-prod.env"
CN_REHEARSAL = COMMON + "PROD_REHEARSAL=1\n"


class CnProfileTest(unittest.TestCase):
    """`--profile cn`（中国站，目前只支持彩排）：不要求 Stripe / EasyPost / PayPal / SES；蓝绿时 SITE_HOSTS 须含两个颜色的后端。"""

    def test_rehearsal_passes_without_us_channels(self):
        rc, out, err = run_check(CN_ENV, CN_REHEARSAL, ["--profile", "cn"])
        self.assertEqual(rc, 0, out + err)
        self.assertIn("预检通过：shop-cn-prod", out)
        self.assertNotIn("STRIPE", out + err)
        self.assertNotIn("EASYPOST", out + err)
        self.assertIn("模拟服务", err)

    def test_site_hosts_must_cover_both_colors_and_buyer_hosts(self):
        # 用 staging 的站点文件去掉生产域名来模拟“没写全”（staging 自己已接受 vsshop.cn，cn-#82）
        staging = (ROOT / "deploy/env/cn-staging.site.env").read_text(encoding="utf-8")
        with tempfile.TemporaryDirectory() as tmp:
            site = Path(tmp) / "site.env"
            site.write_text(staging.replace("www.vsshop.cn,vsshop.cn,", ""), encoding="utf-8")
            rc, out, err = run_check(CN_ENV, CN_REHEARSAL, ["--profile", "cn"],
                                     f"CN_REHEARSAL_SITE_ENV_FILE={site}\n")
        self.assertEqual(rc, 3, out + err)
        for host in ("web-blue:8080", "web-green:8080", "www.vsshop.cn"):
            self.assertIn(host, err)

    def test_recreate_strategy_does_not_need_color_hosts(self):
        rc, out, err = run_check(CN_ENV, CN_REHEARSAL, ["--profile", "cn"],
                                 "DEPLOY_STRATEGY=recreate\nCN_REHEARSAL_SITE_ENV_FILE=deploy/env/cn-prod.site.env\n")
        self.assertEqual(rc, 0, out + err)

    def test_prod_site_template_allows_blue_green(self):
        text = (ROOT / "deploy" / "env" / "cn-prod.site.env").read_text()
        hosts = re.search(r"^SITE_HOSTS=(.*)$", text, re.M).group(1).split(",")
        for h in ("www.vsshop.cn", "vsshop.cn", "web-blue:8080", "web-green:8080"):
            self.assertIn(h, hosts)

    def test_cn_env_requires_cn_profile(self):
        rc, out, err = run_check(CN_ENV, CN_REHEARSAL)
        self.assertEqual(rc, 2, out + err)
        self.assertIn("--profile cn", err)


def rsa_keys(bits=2048):
    """临时生成的 RSA 密钥：（PKCS#8 私钥、PKCS#1 私钥、X.509 公钥），都是单行 Base64 DER。"""
    def run(*args, data=None):
        return subprocess.run(["openssl", *args], input=data, capture_output=True, check=True).stdout
    pem = run("genpkey", "-algorithm", "RSA", "-pkeyopt", f"rsa_keygen_bits:{bits}")
    ders = (run("pkcs8", "-topk8", "-nocrypt", "-outform", "DER", data=pem), run("rsa", "-traditional", "-outform", "DER", data=pem),
            run("pkey", "-pubout", "-outform", "DER", data=pem))
    return tuple(base64.b64encode(d).decode() for d in ders)


class CnLiveChannelsTest(unittest.TestCase):
    """中国站正式凭证预检（cn-#92）：微信支付、支付宝、快递鸟（cn-#93）。凭证是临时生成的，不是真实凭证。"""

    SITE = """\
WECHATPAY_ENVIRONMENT=LIVE
WECHATPAY_MCHID=1600000001
WECHATPAY_APP_ID=wx0123456789abcdef
WECHATPAY_MERCHANT_SERIAL_NO=""" + "A1" * 20 + """
WECHATPAY_PUBLIC_KEY_ID=PUB_KEY_ID_0116000000012026
ALIPAY_ENVIRONMENT=LIVE
ALIPAY_APP_ID=2021006000000001
ALIPAY_SELLER_ID=2088000000000009
KDNIAO_ENVIRONMENT=LIVE
KDNIAO_EBUSINESS_ID=1000001
"""

    @classmethod
    def setUpClass(cls):
        cls.private, cls.pkcs1, cls.public = rsa_keys()

    def secrets(self, **override):
        values = {
            "WECHATPAY_MERCHANT_PRIVATE_KEY": self.private, "WECHATPAY_PUBLIC_KEY": self.public, "WECHATPAY_API_V3_KEY": "k" * 32,
            "ALIPAY_APP_PRIVATE_KEY": self.private, "ALIPAY_PUBLIC_KEY": self.public,
            "KDNIAO_API_KEY": "00000000-0000-0000-0000-000000000000",
        }
        values.update(override)
        return COMMON + "".join(f"SHOP_SECRET_PROD_{k}={v}\n" for k, v in values.items()) + "SHOP_SECRET_KDNIAO_MONTH_CODE=7550000000\n"

    def check(self, site, secrets):
        base = (ROOT / "deploy/env/cn-prod.site.env").read_text(encoding="utf-8")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "site.env"
            path.write_text(base + "\n" + site, encoding="utf-8")
            rc, out, err = run_check(CN_ENV, secrets, ["--profile", "cn"], f"SHOP_SITE_ENV_FILE={path}\n")
        return rc, out + err

    def test_complete_credentials_pass(self):
        rc, text = self.check(self.SITE, self.secrets())
        self.assertEqual(rc, 0, text)

    def test_missing_credentials_are_listed_by_name(self):
        rc, text = self.check("", COMMON)
        self.assertEqual(rc, 3, text)
        for key in ("WECHATPAY_MCHID", "WECHATPAY_ENVIRONMENT", "ALIPAY_APP_ID", "ALIPAY_ENVIRONMENT", "SHOP_SECRET_PROD_WECHATPAY_API_V3_KEY",
                    "SHOP_SECRET_PROD_ALIPAY_APP_PRIVATE_KEY", "SHOP_SECRET_PROD_ALIPAY_PUBLIC_KEY"):
            self.assertIn(key, text)

    def test_sandbox_and_mock_addresses_are_rejected(self):
        rc, text = self.check(self.SITE + "ALIPAY_GATEWAY_URL=https://openapi-sandbox.dl.alipaydev.com/gateway.do\n"
                              "WECHATPAY_BASE_URL=http://wechatpay-mock:12120\n"
                              "ALIPAY_NOTIFY_URL=https://www.vsshop.cn/webhooks/payment/alipay/alipay-main\n"
                              "ALIPAY_APP_PRIVATE_KEY_REF=secret:staging/alipay-sandbox/app-private-key\n", self.secrets())
        self.assertEqual(rc, 3, text)
        for key in ("ALIPAY_GATEWAY_URL", "WECHATPAY_BASE_URL", "ALIPAY_NOTIFY_URL", "ALIPAY_APP_PRIVATE_KEY_REF"):
            self.assertIn(key, text)

    def test_miniprogram_is_optional_but_must_be_complete(self):
        rc, text = self.check(self.SITE, self.secrets())
        self.assertEqual(rc, 0, text)
        self.assertIn("WECHAT_MP_APP_ID 未配置", text)
        mini = self.SITE + "WECHAT_MP_APP_ID=wx0123456789abcdef\n"
        rc, text = self.check(mini, self.secrets() + "WECHAT_MP_APP_SECRET=" + "0a" * 16 + "\n")
        self.assertEqual(rc, 0, text)
        self.assertNotIn("WECHAT_MP_APP_ID 未配置", text)
        rc, text = self.check(self.SITE + "WECHAT_MP_APP_ID=wxfedcba9876543210\nSHOP_WECHAT_APIBASE=http://wechatpay-mock:12120\n",
                              self.secrets() + "WECHAT_MP_APP_SECRET=not-hex-secret\n")
        self.assertEqual(rc, 3, text)
        for key in ("须与 WECHAT_MP_APP_ID 相同", "WECHAT_MP_APP_SECRET", "SHOP_WECHAT_APIBASE"):
            self.assertIn(key, text)
        self.assertNotIn("not-hex-secret", text)

    def test_kdniao_missing_mock_and_free_tier_are_rejected(self):
        rc, text = self.check("", COMMON)
        self.assertEqual(rc, 3, text)
        for key in ("KDNIAO_ENVIRONMENT", "KDNIAO_EBUSINESS_ID", "SHOP_SECRET_KDNIAO_MONTH_CODE", "SHOP_SECRET_PROD_KDNIAO_API_KEY"):
            self.assertIn(key, text)
        rc, text = self.check(self.SITE + "KDNIAO_BASE_URL=http://kdniao-mock:12122\nKDNIAO_TRACKING_TIER=free\n"
                              "KDNIAO_EBUSINESS_ID=1999999\nKDNIAO_MONTH_CODE=7550000001\n", self.secrets(KDNIAO_API_KEY="tooshort"))
        self.assertEqual(rc, 3, text)
        for key in ("KDNIAO_BASE_URL", "KDNIAO_TRACKING_TIER", "KDNIAO_MONTH_CODE：站点文件在公开仓库里", "模拟服务的用户 ID", "SHOP_SECRET_PROD_KDNIAO_API_KEY"):
            self.assertIn(key, text)
        self.assertNotIn("tooshort", text)
        self.assertNotIn("7550000001", text)

    def test_wrong_keys_are_rejected_without_printing_them(self):
        short = rsa_keys(1024)[0]
        rc, text = self.check(self.SITE, self.secrets(ALIPAY_APP_PRIVATE_KEY=self.pkcs1, WECHATPAY_MERCHANT_PRIVATE_KEY=short,
                                                      ALIPAY_PUBLIC_KEY="not-a-key", WECHATPAY_API_V3_KEY="tooshort"))
        self.assertEqual(rc, 3, text)
        for key in ("ALIPAY_APP_PRIVATE_KEY", "WECHATPAY_MERCHANT_PRIVATE_KEY", "ALIPAY_PUBLIC_KEY", "WECHATPAY_API_V3_KEY"):
            self.assertIn("SHOP_SECRET_PROD_" + key, text)
        for value in (self.pkcs1[:40], short[:40], "tooshort"):
            self.assertNotIn(value, text)


if __name__ == "__main__":
    unittest.main()
