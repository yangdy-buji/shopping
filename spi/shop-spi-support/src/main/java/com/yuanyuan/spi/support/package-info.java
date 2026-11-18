/**
 * 客服工具能力契约（平台 SPI 计划 M2；SPI 规范页「能力提供方的统一外形」「Webhook」、客服页「外部客服工具接入」）。入口 {@link
 * com.yuanyuan.spi.support.SupportToolProvider}：必备的 webhook 端口（入站 webhook 与侧栏请求的验签、标准化）与可选的工单端口（取会话、回写字段、
 * 删除会话）。
 *
 * <p>Gorgias / Zendesk 选定前只有通用桩（共享密钥 HMAC，iteration-3 #133）。验签失败与载荷不合规用 {@link com.yuanyuan.spi.SpiException} 的
 * {@code INVALID_REQUEST} 加 {@link SupportReasons} 原因码表达；模型里有明文邮箱与姓名，{@code toString} 一律掩码。
 */
package com.yuanyuan.spi.support;
