package com.yuanyuan.supply.application;

import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierProvider;
import com.yuanyuan.spi.supply.SupplyProfile;
import java.util.function.BiFunction;
import org.springframework.stereotype.Component;

/**
 * 调用货源接入包的唯一入口：一律按单据（或连接）上记录的提供方 code 与连接定向（SPI 规范「选中的提供方落单据，之后按单据定向」），
 * 业务身份取单据的 biz_code。不在数据库事务里调用（调用方保证）。失败一律 {@link SpiException}（分类见运行时）。
 */
@Component
public class SupplierCalls {

    private final SpiInvoker invoker;

    public SupplierCalls(SpiInvoker invoker) {
        this.invoker = invoker;
    }

    public <R> R call(
            String providerCode,
            String connectionId,
            String bizCode,
            BiFunction<SupplierProvider, CallContext, R> callback) {
        String identity = bizCode == null || bizCode.isBlank() ? SupplySettings.dropshipIdentity() : bizCode;
        return invoker.provider(SupplierProvider.class, BizContext.of(identity))
                .byCode(providerCode)
                .connection(connectionId)
                .call(callback);
    }

    /** 提供方的静态声明（不访问外部）。 */
    public SupplyProfile profile(String providerCode, String connectionId) {
        return call(providerCode, connectionId, null, (p, ctx) -> p.profile());
    }

    /** 声明了某能力；提供方不可用时为 false。 */
    public boolean declares(String providerCode, String connectionId, SupplierCapability capability) {
        try {
            return profile(providerCode, connectionId).declares(capability);
        } catch (SpiException e) {
            return false;
        }
    }
}
