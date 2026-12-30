package com.yuanyuan.user.application;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.notification.api.NotificationPrivacyApi;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi.PrivacyTaskReport;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 用户与通知模块的隐私处理器（隐私与合规“权利请求编排”；一期收尾 A1 / A2，设计变更 iteration-4 #306、#316）。
 * 消费本模块发布的 PrivacyRequestCreated（提交后异步执行，失败由事件发布登记重投；后台可重新派发）：
 * <ul>
 *   <li>EXPORT：统计本模块与通知模块的个人数据条数（导出内容由 web-buyer 在下载时按各模块只读接口实时汇总，不另存副本）；</li>
 *   <li>DELETE（删除请求与账户注销共用的删除执行器）：账号处于法律保留时跳过并记录；否则先发注销确认 ACCOUNT_CLOSED，
 *       再去标识化账号（邮箱、电话、昵称、头像、密码置空，status = CLOSED）、删除第三方登录绑定、通行密钥、地址簿、当前同意状态、生命周期、
 *       改邮箱记录、验证码与买家资产（收藏、最近浏览、到货通知），吊销全部会话并删除设备登录记录；通知模块删除站内信。同意证据、风控与审计记录按保留例外保留；</li>
 * </ul>
 * 处理幂等：重复执行只会重复置空 / 删除，不报错。
 */
@Component
class UserPrivacyHandler {

    static final String USER_RETAINED =
            "Consent and opt-out records, fraud-prevention and security logs are kept as" + " permitted by law";
    /** 进入回执邮件（privacy_request.completion_note，按整条原因汇总，变更 iteration-5 #280）：对买家讲清楚即可，保持简短。 */
    static final String NOTIFICATION_RETAINED = "Email logs (2 years) and opt-out lists keep only hashed addresses";

    static final String LEGAL_HOLD = "Kept under a legal hold";

    private static final Logger log = LoggerFactory.getLogger(UserPrivacyHandler.class);

    private final UserMapper users;
    private final JdbcClient jdbc;
    private final LoginSessions sessions;
    private final NotificationPrivacyApi notifications;
    private final PrivacyTaskService tasks;
    private final PrivacyStore store;
    private final PrivacyMails mails;
    private final BuyerAvatars avatars;

    UserPrivacyHandler(
            UserMapper users,
            JdbcClient jdbc,
            LoginSessions sessions,
            NotificationPrivacyApi notifications,
            PrivacyTaskService tasks,
            PrivacyStore store,
            PrivacyMails mails,
            BuyerAvatars avatars) {
        this.users = users;
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.notifications = notifications;
        this.tasks = tasks;
        this.store = store;
        this.mails = mails;
        this.avatars = avatars;
    }

    @ApplicationModuleListener
    void on(PrivacyRequestCreated e) {
        if (e.userId() <= 0) {
            return;
        }
        TaskAction action = TaskAction.valueOf(e.action());
        boolean held = store.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(e.userId()));
        if (e.modules().contains("user")) {
            tasks.reportTask(userTask(e, action, held));
        }
        if (e.modules().contains("notification")) {
            tasks.reportTask(notificationTask(e, action, held));
        }
    }

    private PrivacyTaskReport userTask(PrivacyRequestCreated e, TaskAction action, boolean held) {
        long uid = e.userId();
        return switch (action) {
            case EXPORT -> done(e, "user", action, null, countUserRows(uid));
            case DELETE ->
                held
                        ? done(e, "user", action, LEGAL_HOLD, 0)
                        : done(e, "user", action, USER_RETAINED, erase(e.requestNo(), uid));
            case CORRECT -> null;
        };
    }

    private PrivacyTaskReport notificationTask(PrivacyRequestCreated e, TaskAction action, boolean held) {
        return switch (action) {
            case EXPORT ->
                done(
                        e,
                        "notification",
                        action,
                        null,
                        notifications.exportInbox("BUYER", e.userId()).size()
                                + notifications
                                        .exportPreferences("BUYER", e.userId())
                                        .size());
            case DELETE ->
                held
                        ? done(e, "notification", action, LEGAL_HOLD, 0)
                        : done(
                                e,
                                "notification",
                                action,
                                NOTIFICATION_RETAINED,
                                notifications.erase("BUYER", e.userId()));
            case CORRECT -> null;
        };
    }

    private static PrivacyTaskReport done(
            PrivacyRequestCreated e, String module, TaskAction action, String retained, int rows) {
        return new PrivacyTaskReport(e.requestNo(), module, action, TaskStatus.DONE, retained, rows, null);
    }

    int countUserRows(long uid) {
        int n = users.selectById(uid) == null ? 0 : 1;
        n += count("SELECT COUNT(*) FROM user_address WHERE user_id = :id", uid);
        n += count("SELECT COUNT(*) FROM user_identity WHERE user_id = :id", uid);
        n += count("SELECT COUNT(*) FROM user_wechat_openid WHERE user_id = :id", uid);
        n += count("SELECT COUNT(*) FROM user_passkey WHERE user_id = :id", uid);
        n += count("SELECT COUNT(*) FROM user_tag WHERE user_id = :id", uid);
        n += count("SELECT COUNT(*) FROM auth_session WHERE account_type = 'BUYER' AND account_id = :id", uid);
        n += count(
                "SELECT COUNT(*) FROM consent_record WHERE subject_type = 'USER' AND subject_id = CAST(:id AS CHAR)",
                uid);
        n += count("SELECT COUNT(*) FROM favorite WHERE buyer_id = :id", uid);
        n += count("SELECT COUNT(*) FROM browse_history WHERE buyer_id = :id", uid);
        n += count("SELECT COUNT(*) FROM stock_alert WHERE buyer_id = :id", uid);
        return n;
    }

    /** 删除执行器（删除请求与账户注销共用）。返回处理条数。 */
    int erase(String requestNo, long uid) {
        UserRow u = users.selectById(uid);
        if (u == null) {
            return 0;
        }
        if (u.email != null) {
            // 去标识化之前发送注销确认（之后邮箱不复存在）；sendNow 在本事务提交后发出
            mails.accountClosed(requestNo, uid, u.email);
        }
        // 头像是公开图片，注销时连同文件一起删除（cn-#160）
        avatars.deletePublished(u.avatarUrl);
        LocalDateTime now = store.now();
        int rows = jdbc.sql("""
                        UPDATE `user` SET email = NULL, phone = NULL, nickname = NULL, avatar_url = NULL, password_hash = NULL,
                               email_verified = 0, status = :closed, closed_at = COALESCE(closed_at, :now),
                               version = version + 1, updated_at = :now
                         WHERE id = :id""")
                .param("closed", BuyerStatus.CLOSED.name())
                .param("now", now)
                .param("id", uid)
                .update();
        String sid = String.valueOf(uid);
        rows += jdbc.sql("DELETE FROM user_identity WHERE user_id = :id")
                .param("id", uid)
                .update();
        rows += jdbc.sql("DELETE FROM user_wechat_openid WHERE user_id = :id")
                .param("id", uid)
                .update();
        rows += jdbc.sql("DELETE FROM user_passkey WHERE user_id = :id")
                .param("id", uid)
                .update();
        rows += jdbc.sql("DELETE FROM user_tag WHERE user_id = :id")
                .param("id", uid)
                .update();
        rows += jdbc.sql("DELETE FROM user_address WHERE user_id = :id")
                .param("id", uid)
                .update();
        rows += jdbc.sql("DELETE FROM consent_state WHERE subject_type = 'USER' AND subject_id = :sid")
                .param("sid", sid)
                .update();
        rows += jdbc.sql("DELETE FROM customer_lifecycle WHERE user_id = :id")
                .param("id", uid)
                .update();
        rows += jdbc.sql("DELETE FROM email_change_request WHERE user_id = :id")
                .param("id", uid)
                .update();
        // 买家资产（切片 U1，变更 iteration-5 #210）
        rows += jdbc.sql("DELETE FROM favorite WHERE buyer_id = :id")
                .param("id", uid)
                .update();
        rows += jdbc.sql("DELETE FROM browse_history WHERE buyer_id = :id")
                .param("id", uid)
                .update();
        rows += jdbc.sql("DELETE FROM stock_alert WHERE buyer_id = :id")
                .param("id", uid)
                .update();
        if (u.email != null) {
            rows += jdbc.sql("DELETE FROM otp_challenge WHERE target_hash = :h")
                    .param("h", Hashes.emailHash(u.email))
                    .update();
        }
        if (u.phone != null) {
            rows += jdbc.sql("DELETE FROM otp_challenge WHERE target_hash = :h")
                    .param("h", OtpService.phoneHash(u.phone))
                    .update();
        }
        sessions.revokeAll("BUYER", uid);
        rows += jdbc.sql("DELETE FROM auth_session WHERE account_type = 'BUYER' AND account_id = :id")
                .param("id", uid)
                .update();
        log.info("privacy delete executed: requestNo={} rows={}", requestNo, rows);
        return rows;
    }

    private int count(String sql, long uid) {
        Integer n = jdbc.sql(sql).param("id", uid).query(Integer.class).single();
        return n == null ? 0 : n;
    }
}
