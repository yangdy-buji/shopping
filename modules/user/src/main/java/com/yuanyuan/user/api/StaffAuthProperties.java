package com.yuanyuan.user.api;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 员工认证方式开关（变更 5-#785，规格 R1、§7.8）。放在 user 模块 api：web-admin（登录入口）与 user（账号、应急登录判定）都读这一份。
 *
 * @param staffMode 员工登录方式：LOCAL 本地账号（默认，上线前与 Passport 未就绪时）；PASSPORT 走 Passport OIDC
 * @param breakGlass 本地应急账号（Passport 不可用时的最后手段，默认关闭）
 */
@ConfigurationProperties("shop.auth")
public record StaffAuthProperties(
        @DefaultValue("LOCAL") StaffMode staffMode,
        @DefaultValue BreakGlass breakGlass) {

    /** 员工登录方式。 */
    public enum StaffMode {
        LOCAL,
        PASSPORT
    }

    /**
     * 本地应急账号设置。用 JavaBean 而非 record：属性名 notify 与 Object.notify() 冲突，record 组件不允许。
     */
    public static class BreakGlass {
        /** 是否允许本地应急登录（PASSPORT 模式下才有意义），默认关闭。 */
        private boolean enabled;

        /** 应急登录发生时的通知收件人（逗号分隔的邮箱）。 */
        private List<String> notify = new ArrayList<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getNotify() {
            return notify;
        }

        public void setNotify(List<String> notify) {
            this.notify = notify == null ? new ArrayList<>() : notify;
        }
    }
}
