package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.trade.api.CartApi.CartAdjustment;
import com.yuanyuan.trade.api.CartApi.CartOwner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 购物车写回：读 → 改副本 → 按差异写回，并发冲突重读重试（登录本地事务、游客 Redis 比较 version）。 */
@Component
class CartWriter {

    /** 购物车写回冲突时的最多尝试次数（登录与游客相同）。 */
    static final int MAX_ATTEMPTS = 5;

    private final CartStores stores;
    private final TransactionTemplate tx;

    CartWriter(CartStores stores, TransactionTemplate tx) {
        this.stores = stores;
        this.tx = tx;
    }

    record Mutation(CartModel model, List<CartAdjustment> adjustments, CartModel.Line line) {}

    @FunctionalInterface
    interface Mutator {
        CartModel.Line apply(CartModel model, List<CartAdjustment> adjustments);
    }

    /**
     * 读 → 改副本 → 写回。登录：每次尝试一个本地事务，写回时按读到的 cart_meta.version 条件递增，被并发修改则回滚重试
     * （重试必须开新事务：REPEATABLE READ 下同一事务重读仍是旧快照）；游客：Redis 比较 version。都最多 5 次，仍冲突返回
     * COMMON_CONFLICT。mutator 可能被执行多次，不能有外部副作用。
     */
    Mutation mutate(CartOwner owner, Mutator mutator) {
        if (owner.userId() != null) {
            // cart_meta 行先在事务外建好（INSERT IGNORE 自动提交）：事务内的版本条件更新总有行可比，不会因两个首次写入并发插入而互锁
            stores.ensureUserMeta(owner.userId());
            for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                try {
                    return tx.execute(s -> {
                        CartModel before = stores.loadUser(owner.userId());
                        CartModel after = before.copy();
                        List<CartAdjustment> adj = new ArrayList<>();
                        CartModel.Line line = mutator.apply(after, adj);
                        Map<String, CartModel.Line> temp = new LinkedHashMap<>();
                        after.lines.stream().filter(l -> l.cartItemId == 0).forEach(l -> temp.put(l.lineKey, l));
                        stores.saveUser(owner.userId(), before, after);
                        return new Mutation(after, rekey(adj, temp), line);
                    });
                } catch (CartStores.VersionConflict e) {
                    // 已回滚，重读重试
                }
            }
            throw conflict();
        }
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            CartModel before = stores.loadGuest(owner.guestCartToken());
            CartModel after = before.copy();
            List<CartAdjustment> adj = new ArrayList<>();
            CartModel.Line line = mutator.apply(after, adj);
            if (stores.saveGuest(owner.guestCartToken(), before, after)) {
                return new Mutation(after, adj, line);
            }
        }
        throw conflict();
    }

    private static BizException conflict() {
        return new BizException(
                CommonError.COMMON_CONFLICT,
                MessageText.variant(CommonError.COMMON_CONFLICT, "trade.cartUpdatedElsewhere"));
    }

    /** 新行落库后行键从临时键改为 cart_item_id：调整记录同步改写。 */
    private static List<CartAdjustment> rekey(List<CartAdjustment> adj, Map<String, CartModel.Line> temp) {
        List<CartAdjustment> out = new ArrayList<>();
        for (CartAdjustment a : adj) {
            CartModel.Line l = a.lineKey() == null ? null : temp.get(a.lineKey());
            out.add(l == null ? a : a.withLineKey(l.lineKey));
        }
        return out;
    }

    CartModel load(CartOwner owner) {
        return owner.userId() != null ? stores.loadUser(owner.userId()) : stores.loadGuest(owner.guestCartToken());
    }
}
