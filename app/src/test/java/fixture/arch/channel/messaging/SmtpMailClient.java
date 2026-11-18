package fixture.arch.channel.messaging;

import org.springframework.mail.MailException;

/** 违规夹具（平台 SPI 计划 M1）：平台的消息渠道里放了 SMTP 实现类，并引用 Spring 的邮件类。 */
public class SmtpMailClient {

    public boolean isMailFailure(RuntimeException e) {
        return e instanceof MailException;
    }
}
