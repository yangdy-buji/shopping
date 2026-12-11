package com.yuanyuan.supply.application;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.supply.api.SupplyHealthApi;
import com.yuanyuan.supply.infrastructure.ExceptionRepository;
import com.yuanyuan.supply.infrastructure.InboxRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderQueries;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** {@link SupplyHealthApi} 的实现（只读；提供方声明经运行时取，不访问外部）。调用量与错误率看运行时指标 shop.spi.calls（S8 页面另取）。 */
@Service
class SupplyHealthService implements SupplyHealthApi {

    private final SupplierRepository suppliers;
    private final InboxRepository inbox;
    private final PurchaseOrderQueries poQueries;
    private final ExceptionRepository exceptions;
    private final SupplierCalls calls;
    private final Clock clock;

    SupplyHealthService(
            SupplierRepository suppliers,
            InboxRepository inbox,
            PurchaseOrderQueries poQueries,
            ExceptionRepository exceptions,
            SupplierCalls calls,
            Clock clock) {
        this.suppliers = suppliers;
        this.inbox = inbox;
        this.poQueries = poQueries;
        this.exceptions = exceptions;
        this.calls = calls;
        this.clock = clock;
    }

    @Override
    public HealthView health() {
        Instant now = clock.instant();
        List<ConnectionHealth> out = new ArrayList<>();
        for (SupplierRow s : suppliers.listSuppliers()) {
            for (var c : suppliers.listConnections(s.id())) {
                List<String> declared;
                try {
                    declared = calls.profile(s.providerCode(), c.connectionId()).pushTopics().stream()
                            .map(Enum::name)
                            .sorted()
                            .toList();
                } catch (SpiException e) {
                    declared = List.of();
                }
                Map<String, Instant> topics = new LinkedHashMap<>();
                inbox.lastSeen(c.connectionId()).forEach(t -> topics.put(t.topic(), t.lastReceivedAt()));
                out.add(new ConnectionHealth(
                        s.id(),
                        s.code(),
                        c.connectionId(),
                        s.providerCode(),
                        c.status(),
                        c.healthStatus(),
                        c.lastHealthAt(),
                        c.lastError(),
                        c.lastErrorAt(),
                        declared,
                        topics));
            }
        }
        return new HealthView(
                out,
                poQueries.countOpenByStatus(),
                poQueries.countAcceptedNotShippedBefore(now.minus(Duration.ofHours(24))),
                exceptions.countOpen(),
                now);
    }
}
