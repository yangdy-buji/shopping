package com.yuanyuan.trade.application.cart;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.trade.infrastructure.CartItemMapper;
import com.yuanyuan.trade.infrastructure.CartItemRow;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi;
import com.yuanyuan.user.api.PrivacyTaskApi.PrivacyTaskReport;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 交易模块的隐私处理器（验收修复 B，变更 iteration-5 #330）：删除请求与注销（注销也走 DELETE 请求）清除购物车（cart_item、cart_meta），
 * 此前行留存。订单记录按 7 年法定保留，写在回执的保留说明里。机制同 payment / fulfillment 处理器。
 * 导出只回执条数：购物车是买家自己随时能看的内容。
 */
@Component
class TradePrivacyHandler {

    static final String MODULE = "trade";
    static final String RETAINED = "Order records kept 7 years for tax and accounting";

    private final CartItemMapper cart;
    private final PrivacyTaskApi tasks;
    private final LegalHoldApi holds;

    TradePrivacyHandler(CartItemMapper cart, PrivacyTaskApi tasks, LegalHoldApi holds) {
        this.cart = cart;
        this.tasks = tasks;
        this.holds = holds;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PrivacyRequestCreated e) {
        if (e.modules() == null || !e.modules().contains(MODULE)) {
            return;
        }
        TaskAction action = TaskAction.valueOf(e.action());
        if (action == TaskAction.CORRECT) {
            return;
        }
        tasks.reportTask(action == TaskAction.EXPORT ? export(e) : erase(e));
    }

    PrivacyTaskReport export(PrivacyRequestCreated e) {
        long n = e.userId() <= 0 ? 0 : cart.selectCount(new QueryWrapper<CartItemRow>().eq("user_id", e.userId()));
        return new PrivacyTaskReport(e.requestNo(), MODULE, TaskAction.EXPORT, TaskStatus.DONE, null, (int) n, null);
    }

    PrivacyTaskReport erase(PrivacyRequestCreated e) {
        long userId = e.userId();
        int deleted = 0;
        if (userId > 0 && !holds.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(userId))) {
            deleted = cart.delete(new QueryWrapper<CartItemRow>().eq("user_id", userId));
            cart.deleteMeta(userId);
        }
        return new PrivacyTaskReport(
                e.requestNo(), MODULE, TaskAction.DELETE, TaskStatus.DONE, RETAINED, deleted, null);
    }
}
