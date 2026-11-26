package fixture.arch.channel.messaging;

import com.yuanyuan.xs.notification.EmailNotificationPort;

/** 合规夹具（变更 b2b-#40）：消息渠道里引用 xs 的邮件 RPC 契约。 */
public class XsMailClientOk {

    public boolean available(EmailNotificationPort port) {
        return port != null;
    }
}
