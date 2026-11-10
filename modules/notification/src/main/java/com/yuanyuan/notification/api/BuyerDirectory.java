package com.yuanyuan.notification.api;

import java.util.List;

/**
 * 买家枚举（依赖倒置，与 {@link RecipientResolver} 同一模式，变更 iteration-5 #525）：通知模块不依赖用户模块，分批告知（POLICY_UPDATE）时
 * 按 id 翻页取有账号且未注销的买家，由用户模块实现。只返回 id，地址仍经 RecipientResolver 取。
 */
public interface BuyerDirectory {

    /** @return id 大于 afterId 的买家，id 升序，至多 limit 个；空 = 翻完 */
    List<Long> activeBuyerIdsAfter(long afterId, int limit);
}
