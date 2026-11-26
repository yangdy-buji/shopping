package fixture.arch.notification;

import com.yuanyuan.xs.notification.EmailNotificationPort;

/** 违规夹具（变更 b2b-#40）：业务模块绕过消息渠道直接调 xs 的邮件 RPC。 */
public class DirectXsMailer {

    public boolean available(EmailNotificationPort port) {
        return port != null;
    }
}
