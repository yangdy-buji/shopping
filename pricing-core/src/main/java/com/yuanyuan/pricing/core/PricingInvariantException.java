package com.yuanyuan.pricing.core;

/**
 * 计价恒等式或输入一致性被破坏（专题“价格与金额一致性”§7：属于程序缺陷，拒绝下单并告警）。交易捕获后记错误日志并返回通用错误，不向买家暴露细节。
 */
public class PricingInvariantException extends IllegalStateException {

    public PricingInvariantException(String message) {
        super(message);
    }
}
