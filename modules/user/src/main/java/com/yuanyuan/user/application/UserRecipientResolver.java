package com.yuanyuan.user.application;

import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 通知收件人解析（设计变更 C1 依赖倒置：接口在 notification.api，由用户模块实现；迭代 1 推迟到迭代 2）。
 * 先按买家解析（状态 CLOSED 视为注销，不返回），再按员工解析（只返回 ACTIVE）。一期买家只有邮箱渠道，phone 为空。
 * 账号没有语言偏好，locale 取站点语言（cn-#57）：中国站 zh-CN，其余 en-US。
 * 返回值含明文邮箱：只交给通知模块用于本次发送，不写日志与事件（Recipient.toString 已掩码）。
 */
@Component
class UserRecipientResolver implements RecipientResolver {

    static String locale() {
        return com.yuanyuan.common.site.SiteContext.chinaSite() ? "zh-CN" : "en-US";
    }

    private final UserMapper users;
    private final AdminAccountMapper admins;

    UserRecipientResolver(UserMapper users, AdminAccountMapper admins) {
        this.users = users;
        this.admins = admins;
    }

    @Override
    public Optional<Recipient> resolve(long userId) {
        UserRow u = users.selectById(userId);
        if (u != null) {
            if (BuyerStatus.CLOSED.is(u.status) || u.email == null || u.email.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new Recipient(u.id, u.email, null, locale()));
        }
        AdminAccountRow a = admins.selectById(userId);
        if (a != null && AdminStatus.ACTIVE.is(a.status) && a.loginEmail != null) {
            return Optional.of(new Recipient(a.id, a.loginEmail, null, locale()));
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> buyerPhone(long userId) {
        UserRow u = users.selectById(userId);
        return u == null || BuyerStatus.CLOSED.is(u.status) || u.phone == null || u.phone.isBlank()
                ? Optional.empty()
                : Optional.of(u.phone);
    }
}
