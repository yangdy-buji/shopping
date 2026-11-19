package com.yuanyuan.spi.trend;

import com.yuanyuan.common.Money;
import java.util.Objects;
import java.util.Optional;

/**
 * 信号里带的商品提示（标题、图片、观察到的价格、链接）。
 *
 * @param title 商品标题
 * @param imageUrl 图片链接
 * @param observedPrice 来源上观察到的价格
 * @param url 商品链接
 */
public record ProductHint(
        String title, Optional<String> imageUrl, Optional<Money> observedPrice, Optional<String> url) {

    public ProductHint {
        Objects.requireNonNull(title, "title");
        if (title.isBlank()) {
            throw new IllegalArgumentException("product hint title is required");
        }
        imageUrl = imageUrl == null ? Optional.empty() : imageUrl.filter(s -> !s.isBlank());
        observedPrice = observedPrice == null ? Optional.empty() : observedPrice;
        url = url == null ? Optional.empty() : url.filter(s -> !s.isBlank());
    }

    public static ProductHint titled(String title) {
        return new ProductHint(title, Optional.empty(), Optional.empty(), Optional.empty());
    }
}
