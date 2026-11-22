package com.yuanyuan.spi.supply;

import java.util.List;

/**
 * 余额流水的一页（{@link PaymentPort#statement}，平台 SPI S9）。
 *
 * @param txns 本页流水
 * @param nextCursor 下一页游标；没有下一页为 null
 */
public record WalletStatement(List<WalletTxn> txns, String nextCursor) {
    public WalletStatement {
        txns = Models.list(txns);
        nextCursor = nextCursor == null || nextCursor.isBlank() ? null : nextCursor;
    }
}
