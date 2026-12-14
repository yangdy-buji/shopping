"""scripts/lib/deploy-common.sh rsa_private_der_b64 的单元测试：模拟服务（微信支付、支付宝）的私钥必须是 PKCS#8 DER。

OpenSSL 3.0（Ubuntu 22.04 的系统版本）`genpkey -outform DER` 输出 PKCS#1，Node 模拟服务与支付接入包只认 PKCS#8，
启动报 ERR_OSSL_ASN1_WRONG_TAG（中国站境内部署验证机 cn-trial 发现）。所以生成后一律经 `openssl pkcs8 -topk8` 转换。
运行：python3 -m unittest scripts/test_deploy_mock_keys.py
"""

import base64
import os
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "deploy-common.sh"
# rsaEncryption 1.2.840.113549.1.1.1 的 DER 编码：PKCS#8 在 AlgorithmIdentifier 里带它，PKCS#1 没有
RSA_ENCRYPTION_OID = bytes.fromhex("06092a864886f70d010101")


def generate() -> bytes:
    env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": os.environ.get("HOME", "/tmp")}
    p = subprocess.run(["bash", "-c", f'. "{LIB}"; rsa_private_der_b64'], env=env, capture_output=True, text=True, check=True)
    return base64.b64decode(p.stdout.strip())


class RsaPrivateDerTest(unittest.TestCase):
    def test_is_pkcs8_with_rsa_algorithm_identifier(self):
        der = generate()
        # PrivateKeyInfo ::= SEQUENCE { version INTEGER 0, AlgorithmIdentifier SEQUENCE { rsaEncryption, NULL }, OCTET STRING }
        self.assertEqual(der[0], 0x30)
        self.assertIn(RSA_ENCRYPTION_OID, der[:32])

    def test_openssl_reads_it_as_pkcs8(self):
        der = generate()
        p = subprocess.run(["openssl", "pkcs8", "-inform", "DER", "-nocrypt", "-in", "/dev/stdin", "-out", "/dev/null"],
                           input=der, capture_output=True, check=False)
        self.assertEqual(p.returncode, 0, p.stderr.decode(errors="replace"))

    def test_single_line_base64(self):
        env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": os.environ.get("HOME", "/tmp")}
        out = subprocess.run(["bash", "-c", f'. "{LIB}"; rsa_private_der_b64'], env=env, capture_output=True, text=True, check=True).stdout
        self.assertNotIn("\n", out.strip())


if __name__ == "__main__":
    unittest.main()
