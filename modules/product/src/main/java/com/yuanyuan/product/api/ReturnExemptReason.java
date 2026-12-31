package com.yuanyuan.product.api;

/**
 * 不支持七天无理由退货的法定理由（中国站，cn-#167；《网络购买商品七日无理由退货暂行办法》第六条列举的四类）。发品时选“不支持”必须选其中一个，
 * 不能任意关闭。第七条“经消费者购买时确认”的几类要在下单时逐单确认，还没有这一步，所以不提供。
 */
public enum ReturnExemptReason {
    /** 消费者定作的商品。 */
    CUSTOM_MADE,
    /** 鲜活易腐的商品。 */
    PERISHABLE,
    /** 在线下载或消费者拆封的音像制品、计算机软件等数字化商品。 */
    DIGITAL,
    /** 交付的报纸、期刊。 */
    PERIODICAL
}
