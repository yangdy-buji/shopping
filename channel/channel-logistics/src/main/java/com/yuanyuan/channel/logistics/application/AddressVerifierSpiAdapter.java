package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.api.AddressVerifier;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.AddressCheck;
import com.yuanyuan.spi.logistics.AddressVerification;
import com.yuanyuan.spi.logistics.ShippingProvider;
import com.yuanyuan.spi.runtime.SpiInvoker;

/**
 * 地址校验的平台侧适配（平台 SPI 计划 M3）：{@code shop.channel.logistics.address-verifier=easypost} 时经物流接入包的地址校验端口
 * （按站点身份上的物流绑定选提供方，一期 {@code easypost}）；{@code stub} 时根本不调包，用平台默认实现 {@code StubAddressVerifier}（M3-3）。
 *
 * <p>熔断由契约方法上的 {@code @SpiOperation(breakerGroup = "address")} 决定，熔断名 {@code easypost-address}（与迁移前一致）；400、404、422 是
 * {@code INVALID_REQUEST}，不计入。任何失败（含熔断打开）都抛 CHANNEL_ADDRESS_VERIFY_UNAVAILABLE，调用方现有降级不变（跳过校验、提示买家核对）。
 * 建议地址沿用请求里的姓名与电话（供应商只返回地址）。
 */
public final class AddressVerifierSpiAdapter implements AddressVerifier {

    private final SpiInvoker invoker;
    private final String siteIdentity;

    public AddressVerifierSpiAdapter(SpiInvoker invoker, String siteIdentity) {
        this.invoker = invoker;
        this.siteIdentity = siteIdentity;
    }

    @Override
    public Verification verify(AddressInput a) {
        AddressCheck check = new AddressCheck(
                a.name(),
                a.phone(),
                new Address(a.line1(), a.line2(), a.city(), a.region(), a.postalCode(), a.country()));
        AddressVerification v;
        try {
            v = invoker.provider(ShippingProvider.class, BizContext.of(siteIdentity))
                    .call((p, ctx) -> p.addresses()
                            .orElseThrow(() -> SpiException.unsupported("addresses"))
                            .verify(ctx, check));
        } catch (SpiException e) {
            throw e.notSent()
                    ? new BizException(
                            LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE,
                            MessageText.variant(LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE, "circuitOpen"))
                    : new BizException(
                            LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE,
                            LogisticsError.CHANNEL_ADDRESS_VERIFY_UNAVAILABLE.defaultMessage(),
                            e);
        }
        Address s = v.suggested();
        return new Verification(
                v.deliverable(),
                s == null
                        ? null
                        : new AddressInput(
                                a.name(),
                                a.phone(),
                                s.line1(),
                                s.line2(),
                                s.city(),
                                s.state(),
                                s.postalCode(),
                                s.country()),
                v.poBox(),
                v.military(),
                v.residential(),
                v.messages());
    }
}
