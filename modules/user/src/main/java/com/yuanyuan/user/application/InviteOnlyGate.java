package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.user.api.InviteOnlyApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.PhoneNumbers;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 邀约内测的唯一判定（cn-#108）：注册与下单都问这里。名单里写错的号码忽略（不放行），不影响其他号码。 */
@Component
class InviteOnlyGate implements InviteOnlyApi {

    static final String ENABLED_KEY = "site.invite-only.enabled";
    static final String PHONES_KEY = "site.invite-only.phones";
    static final String NOTICE_KEY = "site.invite-only.notice";

    private final SysConfig config;
    private final UserMapper users;

    InviteOnlyGate(SysConfig config, UserMapper users) {
        this.config = config;
        this.users = users;
    }

    /** 将要新建账号（或给未注册的号码发码）时调用；邮箱注册传 null，打开时一律拒绝。 */
    void requireSignUp(String e164) {
        if (enabled() && !invited(e164)) {
            throw new BizException(UserError.AUTH_INVITE_ONLY);
        }
    }

    @Override
    public boolean canOrder(long userId) {
        if (!enabled()) {
            return true;
        }
        UserRow u = users.selectById(userId);
        return u != null && invited(u.phone);
    }

    @Override
    public Optional<String> notice() {
        return enabled() ? config.get(NOTICE_KEY).map(String::strip).filter(s -> !s.isEmpty()) : Optional.empty();
    }

    private boolean enabled() {
        return config.getBoolean(ENABLED_KEY, false);
    }

    private boolean invited(String e164) {
        return e164 != null
                && Arrays.stream(config.getString(PHONES_KEY, "").split("[,，;；\\s]+"))
                        .anyMatch(p -> e164.equals(PhoneNumbers.normalize(p, SiteContext.chinaSite())));
    }
}
