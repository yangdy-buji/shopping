/**
 * 业务方签发、支付模块验签的令牌（总纲 §3；支付“服务接口”）：交易（及二期结算）签发，支付只验签不回调签发方。
 * 签发方与支付共用同一 record 与签名规范化顺序（{@code canonicalPayload}）；签名算法与密钥（按环境隔离、定期轮换）由实现决定，
 * 本包只定义契约。
 */
package com.yuanyuan.common.paytoken;
