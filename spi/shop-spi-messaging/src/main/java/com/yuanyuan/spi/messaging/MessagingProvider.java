package com.yuanyuan.spi.messaging;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;

/**
 * 消息供应商（SMTP / SES SMTP 端点、以后的 SES API、Twilio……）。按能力拆成端口（SPI 规范页「能力提供方的统一外形」）：发邮件的供应商提供
 * {@link #email()}，发短信的提供 {@link #sms()}。声明的 {@link MessagingCapability} 必须与提供的端口一致（TCK 校验）。
 *
 * <p>端口方法以 {@code CallContext} 为首参：连接参数（服务器、发件人……）、凭证都从这里取，包不自己读配置与环境变量。{@code health} 只看本连接的参数与凭证是否齐全，
 * 不访问外部系统、不发信。
 *
 * <p>契约 1.1（退信与投诉回调）：新增可选的 {@link #feedback()}（能力 {@code EMAIL_FEEDBACK}），把供应商推来的退信、投诉回调验签并解析成标准的
 * {@link MailFeedback}；缺省没有。只做回调、不发信的提供方（如 Resend 的回调包，发信仍走 SMTP 包）可以只声明这一项能力。
 */
@SpiContract(capability = "messaging", version = "1.1")
public interface MessagingProvider extends CapabilityProvider {

    /** 邮件端口；不发邮件的供应商返回空。 */
    Optional<EmailPort> email();

    /** 短信端口；不发短信的供应商返回空。 */
    Optional<SmsPort> sms();

    /** 退信与投诉回调端口（契约 1.1）；不处理回调的供应商返回空（缺省）。 */
    default Optional<FeedbackPort> feedback() {
        return Optional.empty();
    }
}
