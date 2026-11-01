package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.Quantity;

/**
 * 包裹内商品摘要（PackageShipped）：title 为通知邮件补充——通知模块不能调用履约与交易，只能取事件负载（变更 iteration-3 #17）。
 */
public record PackageLineBrief(long itemId, long offerId, long productId, String title, Quantity quantity) {}
