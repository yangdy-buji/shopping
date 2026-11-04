package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.domain.CheckoutSession;
import java.util.List;

/**
 * 结算页操作处理器（专题“结算页与购物车组件化协议”§4.2）：校验并返回新的输入。新增一种操作 = 新增一个 CheckoutAction 子类型 + 一个处理器。
 * 迭代 2 的处理器都没有外部副作用（时段占用随服务类商品），撤销动作为空。校验失败抛 {@link Invalid}（带面向买家的原因）。
 */
public interface CheckoutActionHandler<A extends CheckoutAction> {

    Class<A> actionType();

    Outcome apply(CheckoutSession.Input input, A action, Context ctx);

    /** NONE：不重算，复用上次结果；PRICE：重算价格、优惠与税；FULL：含预拆单、运费与税。 */
    enum RecalcScope {
        NONE,
        PRICE,
        FULL
    }

    RecalcScope scope(A action);

    record Outcome(CheckoutSession.Input input, List<CheckoutApi.PriceChange> notices) {
        public static Outcome of(CheckoutSession.Input input) {
            return new Outcome(input, List.of());
        }
    }

    /** @param last 最近一次计算结果（会话旁缓存），可空 */
    record Context(long userId, CheckoutApi.CheckoutResult last, String sid) {
        public Context(long userId, CheckoutApi.CheckoutResult last) {
            this(userId, last, null);
        }
    }

    /**
     * 操作校验失败（CHECKOUT_ACTION_INVALID）。原因只给文案 key（提示文案 I18N 第二阶段 · 交易，iteration-4 #290）：
     * {@link #getMessage()} 是基础资源文件的英文（错误体 details.reason 仍用它），{@link #text()} 供异常按 Locale 解析。
     */
    final class Invalid extends RuntimeException {
        private final transient MessageText text;

        public Invalid(MessageText text) {
            super(DefaultMessages.find(text).orElse(text.key()));
            this.text = text;
        }

        public MessageText text() {
            return text;
        }
    }
}
