package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.net.URI;
import java.util.List;

/** 售后索赔（{@code CLAIM_REFUND} / {@code CLAIM_RESHIP} / {@code CLAIM_RETURN}）。 */
public interface ClaimPort {

    @SpiOperation(timeoutMs = SupplyTimeouts.QUERY_MS)
    ClaimOptions claimOptions(CallContext ctx, SupplierOrderRef ref, List<ClaimLine> lines);

    /** 发起索赔；{@code req.claimNo()} 为幂等键，重复调用返回同一索赔单。 */
    @SpiOperation(breaker = true, breakerGroup = "claims", timeoutMs = SupplyTimeouts.WRITE_MS)
    ClaimView createClaim(CallContext ctx, ClaimRequest req);

    @SpiOperation(timeoutMs = SupplyTimeouts.QUERY_MS)
    ClaimView getClaim(CallContext ctx, ClaimRef ref);

    @SpiOperation(timeoutMs = SupplyTimeouts.WRITE_MS)
    void cancelClaim(CallContext ctx, ClaimRef ref);

    /** 回复供应商的追问（说明不得含买家个人信息；证据为有时效的签名地址）。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.WRITE_MS)
    void reply(CallContext ctx, ClaimRef ref, String message, List<URI> evidence);
}
