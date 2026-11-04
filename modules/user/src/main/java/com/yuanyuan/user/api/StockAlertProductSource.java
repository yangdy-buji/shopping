package com.yuanyuan.user.api;

import java.util.Optional;

/**
 * 到货通知发送前取商品信息（依赖倒置，同 notification 的 RecipientResolver）：用户模块不依赖商品，接口放在这里，由商品模块实现。
 * 变更 iteration-5 #204。
 */
public interface StockAlertProductSource {

    /** 产品不存在时为空。 */
    Optional<AlertProduct> find(long offerId, long productId);

    /**
     * @param url 站内相对路径
     * @param onSale 产品 ACTIVE 且 offer 在售：否则先不发，等重新上架
     */
    record AlertProduct(String title, String url, boolean onSale) {}
}
