package com.yuanyuan.user.domain;

/** 员工账号状态（admin_account.status，库里存枚举名）。停用即清除其全部会话。 */
public enum AdminStatus {
    ACTIVE,
    DISABLED;

    /** 库里的值是否为本状态（行对象的 status 仍是字符串）。 */
    public boolean is(String stored) {
        return name().equals(stored);
    }
}
