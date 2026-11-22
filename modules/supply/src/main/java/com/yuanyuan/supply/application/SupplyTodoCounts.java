package com.yuanyuan.supply.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.supply.infrastructure.ClaimRepository;
import com.yuanyuan.supply.infrastructure.WalletRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 供应链待办计数（平台 SPI S9 步骤 8，工作台「供应链」分组，#773 的分组方式；platform-spi #910）。只读本模块的表：
 * SUPPLY_CLAIM_PENDING 待提交的索赔草稿、SUPPLY_RECON_DIFF 未处理的对账差异（OPEN；跨日待复核 PENDING_NEXT_DAY 不算）、
 * SUPPLY_WALLET_LOW 余额低于水位的未结工单。
 */
@Component
class SupplyTodoCounts implements TodoCountApi {

    static final Set<String> TYPES = Set.of("SUPPLY_CLAIM_PENDING", "SUPPLY_RECON_DIFF", "SUPPLY_WALLET_LOW");

    private final ClaimRepository claims;
    private final WalletRepository wallet;
    private final SupplyExceptions exceptions;

    SupplyTodoCounts(ClaimRepository claims, WalletRepository wallet, SupplyExceptions exceptions) {
        this.claims = claims;
        this.wallet = wallet;
        this.exceptions = exceptions;
    }

    @Override
    public Set<String> types() {
        return TYPES;
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String t : requested(types)) {
            switch (t) {
                case "SUPPLY_CLAIM_PENDING" -> out.put(t, claims.countByStatus("DRAFT"));
                case "SUPPLY_RECON_DIFF" -> out.put(t, wallet.countDiffs("OPEN", null));
                case "SUPPLY_WALLET_LOW" -> out.put(t, exceptions.countOpen(SupplyExceptions.WALLET_LOW));
                default -> {
                    // 未知类型忽略
                }
            }
        }
        return out;
    }
}
