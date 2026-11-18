package com.yuanyuan.spi.support;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;

/**
 * 外部客服工具提供方（通用桩、Gorgias、Zendesk……）。按能力拆成端口（SPI 规范页「能力提供方的统一外形」）：webhook 端口必备；能访问工具会话的提供
 * {@link #tickets()}。声明的 {@link SupportCapability} 必须与提供的端口一致（TCK 校验）；{@link SupportCapability#EXTERNAL_CALLS} 不对应端口，
 * 表示工单端口真的访问外部系统（桩不声明，平台的调用记录据此记 STUBBED 还是 OK）。
 *
 * <p>端口方法以 {@code CallContext} 为首参：连接、凭证（共享密钥等）、合并后的参数、时钟都从这里取，包不自己读配置与环境变量。
 * {@code health} 只看本连接的凭证是否齐全，不访问外部系统。
 */
@SpiContract(capability = "support", version = "1.0")
public interface SupportToolProvider extends CapabilityProvider {

    /** 入站 webhook 与侧栏请求的验签、标准化（必备）。 */
    WebhookPort webhooks();

    /** 工具里的会话：取快照、回写自定义字段、删除会话。 */
    Optional<TicketPort> tickets();
}
