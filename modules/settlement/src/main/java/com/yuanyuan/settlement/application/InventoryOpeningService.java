package com.yuanyuan.settlement.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.settlement.api.InventoryOpeningApi;
import com.yuanyuan.settlement.domain.InventoryPostingRules;
import com.yuanyuan.settlement.domain.Journal;
import com.yuanyuan.settlement.domain.PostingRules;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 期初库存估值补记（UAT E20，变更 iteration-5 #726）；规则见 {@link PostingRules#forOpeningValuation}。 */
@Service
class InventoryOpeningService implements InventoryOpeningApi {

    private static final Logger log = LoggerFactory.getLogger(InventoryOpeningService.class);

    private final LedgerService ledger;
    private final Clock clock;

    InventoryOpeningService(LedgerService ledger, Clock clock) {
        this.ledger = ledger;
        this.clock = clock;
    }

    @Override
    @Transactional
    public OpeningPostResult postOpeningValuation(Money amount) {
        Journal j = InventoryPostingRules.forOpeningValuation(amount, clock.instant());
        if (j == null) {
            return new OpeningPostResult(Outcome.NOTHING, null);
        }
        String journalNo = ledger.postNo(j);
        if (journalNo == null) {
            log.warn("opening inventory valuation already posted, amount {} ignored", amount.toPlainString());
            return new OpeningPostResult(Outcome.ALREADY_POSTED, null);
        }
        log.info("opening inventory valuation posted: journal={} amount={}", journalNo, amount.toPlainString());
        return new OpeningPostResult(Outcome.POSTED, journalNo);
    }
}
