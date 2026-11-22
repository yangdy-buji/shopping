-- 归属：config（feature_flag）。平台 SPI 计划 MC（2026-11-21 用户决定提前，设计变更见 docs/design-changes/platform-spi.md）：删除支付旧实现
-- channel-payment-legacy 后代码不再读取 spi.cutover.payment。前向兼容：不删行、不改 enabled（保持 1）——回退到 MC 之前的镜像时，旧代码把
-- 0 或「没有这一行」当作走旧实现，保留 1 才能让回退后的镜像仍走接入包。只把说明改为已停用。
UPDATE feature_flag
SET description = '已停用（MC 删除支付旧实现，代码不再读取）；保持 1，回退到 MC 之前的镜像时仍走接入包',
    version = version + 1,
    updated_at = UTC_TIMESTAMP(3)
WHERE flag_key = 'spi.cutover.payment';
