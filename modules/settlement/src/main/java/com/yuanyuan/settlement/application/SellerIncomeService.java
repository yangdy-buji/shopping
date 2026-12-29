package com.yuanyuan.settlement.application;

import com.yuanyuan.settlement.api.SellerIncomeApi;
import com.yuanyuan.settlement.infrastructure.ClearingMapper;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 平台入驻商家的收入汇总（iteration-5 #1073）。 */
@Service
class SellerIncomeService implements SellerIncomeApi {

    private final ClearingMapper mapper;

    SellerIncomeService(ClearingMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SellerIncome> income(Instant from, Instant to) {
        LocalDateTime start = LocalDateTime.ofInstant(from, ZoneOffset.UTC);
        LocalDateTime end = LocalDateTime.ofInstant(to, ZoneOffset.UTC);
        Map<Long, Long> refunded =
                mapper.fullyRefunded(start, end).stream().collect(Collectors.toMap(r -> r.sellerId, r -> r.orders));
        return mapper.income(start, end).stream()
                .map(r -> new SellerIncome(
                        r.sellerId,
                        r.sales,
                        r.refunds,
                        r.platformFees,
                        r.orders - refunded.getOrDefault(r.sellerId, 0L),
                        r.currency))
                .toList();
    }
}
