package com.yuanyuan.spi.invoice;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;

/**
 * 电子发票服务商（诺诺、百望……）。按能力拆成端口（SPI 规范页「能力提供方的统一外形」）：开票端口必备（ISSUE、QUERY）；能红冲的提供 {@link #red()}
 * （RED），能推送开票结果的提供 {@link #callbacks()}（CALLBACK）。声明的 {@link InvoiceCapability} 必须与提供的端口一致（TCK 校验）。
 *
 * <p>端口方法以 {@code CallContext} 为首参：连接、凭证、令牌缓存、合并后的参数（销方税号、开票人等）都从这里取，包不自己读配置与环境变量。
 * {@code health} 只看本连接的凭证与参数是否齐全，不访问外部系统。
 */
@SpiContract(capability = "invoice", version = "1.0")
public interface InvoiceProvider extends CapabilityProvider {

    /** 开蓝票与查询。 */
    InvoicePort invoices();

    /** 红冲（数电票全额红冲）；不支持的服务商返回空。 */
    default Optional<RedPort> red() {
        return Optional.empty();
    }

    /** 开票结果推送的验签与解析；不推送或推送格式未接入的返回空（平台靠查询轮询）。 */
    default Optional<CallbackPort> callbacks() {
        return Optional.empty();
    }
}
