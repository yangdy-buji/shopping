package com.yuanyuan.common.crypto;

/**
 * 应用层加密（非功能与安全基线 §10：TOTP 密钥、敏感字段）。一期实现为 AES-GCM + 环境变量中的数据密钥，
 * AWS 阶段换成 KMS 信封加密，调用方不变。密文自带版本前缀，便于轮换密钥。
 */
public interface SecretCipher {
    byte[] encrypt(byte[] plaintext);

    byte[] decrypt(byte[] ciphertext);
}
