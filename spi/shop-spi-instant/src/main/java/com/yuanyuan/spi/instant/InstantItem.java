package com.yuanyuan.spi.instant;

import com.yuanyuan.common.Money;
import java.util.Objects;

/** 货品明细（骑手核对用）。 */
public record InstantItem(String name, int quantity, Money unitPrice) {

    public InstantItem {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("item name is required");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException("item quantity must be positive");
        }
        Objects.requireNonNull(unitPrice, "unitPrice");
    }
}
