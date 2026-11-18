package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 预付余额（{@link SupplierCapability#WALLET_BALANCE}）。
 *
 * @param available 可用余额
 * @param frozen 冻结金额（没有时为 0）
 * @param asOf 供应商给出的时间（未知时取调用时间）
 */
public record WalletBalance(Money available, Money frozen, Instant asOf) {

    public WalletBalance {
        Models.required(available, "wallet.available");
        frozen = frozen == null ? Money.zero(available.currency()) : frozen;
        Models.required(asOf, "wallet.asOf");
    }
}
