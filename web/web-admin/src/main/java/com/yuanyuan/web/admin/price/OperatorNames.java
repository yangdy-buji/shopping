package com.yuanyuan.web.admin.price;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.AdminAccountApi;
import java.util.HashMap;
import java.util.Map;

/**
 * 改价日志的操作人姓名（变更 iteration-5 #793）：按员工账号取姓名，同一次请求里每人只查一次；operatorId 为 0（系统、定时任务）或账号已不存在时
 * 为 null，前端显示“系统”或原 id。做法同客服工作台的 {@code ChatAdminSupport.Names}。
 */
final class OperatorNames {

    private final AdminAccountApi accounts;
    private final Map<Long, String> cache = new HashMap<>();

    OperatorNames(AdminAccountApi accounts) {
        this.accounts = accounts;
    }

    String of(long accountId) {
        if (accountId <= 0) {
            return null;
        }
        return cache.computeIfAbsent(accountId, id -> {
            try {
                return accounts.getAccount(id).name();
            } catch (BizException e) {
                return null;
            }
        });
    }
}
