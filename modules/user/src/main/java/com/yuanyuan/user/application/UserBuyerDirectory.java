package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.notification.api.BuyerDirectory;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.util.List;
import org.springframework.stereotype.Component;

/** 给通知模块分批告知用（变更 iteration-5 #525）：有邮箱且未注销的买家，主键翻页。封禁买家仍要收政策变更告知（账号还在、条款仍约束）。 */
@Component
class UserBuyerDirectory implements BuyerDirectory {

    private final UserMapper users;

    UserBuyerDirectory(UserMapper users) {
        this.users = users;
    }

    @Override
    public List<Long> activeBuyerIdsAfter(long afterId, int limit) {
        return users
                .selectList(new QueryWrapper<UserRow>()
                        .select("id")
                        .gt("id", afterId)
                        .ne("status", BuyerStatus.CLOSED.name())
                        .isNotNull("email")
                        .orderByAsc("id")
                        .last("LIMIT " + Math.max(1, Math.min(limit, 5000))))
                .stream()
                .map(u -> u.id)
                .toList();
    }
}
