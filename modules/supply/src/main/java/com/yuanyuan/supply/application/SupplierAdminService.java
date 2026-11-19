package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.config.ConnectionSettings;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.PaymentMode;
import com.yuanyuan.spi.supply.SupplyProfileValidator;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.ConnectionRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** {@link SupplierAdminApi} 的实现。 */
@Service
class SupplierAdminService implements SupplierAdminApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SupplierRepository repo;
    private final SpiConnections connections;
    private final SupplierCalls calls;
    private final IdGenerator ids;
    private final Clock clock;

    SupplierAdminService(
            SupplierRepository repo, SpiConnections connections, SupplierCalls calls, IdGenerator ids, Clock clock) {
        this.repo = repo;
        this.connections = connections;
        this.calls = calls;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public long createSupplier(SaveSupplierCommand cmd) {
        validate(cmd);
        if (repo.supplierCodeExists(cmd.code().trim())) {
            throw new BizException(SupplyError.SUP_SUPPLIER_CODE_DUPLICATE);
        }
        long id = ids.nextId();
        try {
            repo.insertSupplier(row(id, cmd, STATUS_ACTIVE, 0), cmd.operatorId(), clock.instant());
        } catch (DuplicateKeyException e) {
            throw new BizException(SupplyError.SUP_SUPPLIER_CODE_DUPLICATE);
        }
        return id;
    }

    @Override
    @Transactional
    public void updateSupplier(long supplierId, SaveSupplierCommand cmd, int expectedVersion) {
        validate(cmd);
        SupplierRow cur = supplier(supplierId);
        if (!cur.code().equals(cmd.code().trim())
                || !cur.providerCode().equals(cmd.providerCode().trim())) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        if (repo.updateSupplier(
                        row(supplierId, cmd, cur.status(), cur.version()),
                        expectedVersion,
                        cmd.operatorId(),
                        clock.instant())
                == 0) {
            throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
        }
    }

    @Override
    @Transactional
    public void changeSupplierStatus(long supplierId, String status, long operatorId) {
        if (!STATUS_ACTIVE.equals(status) && !STATUS_SUSPENDED.equals(status)) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        supplier(supplierId);
        repo.updateSupplierStatus(supplierId, status, operatorId, clock.instant());
    }

    @Override
    public SupplierView getSupplier(long supplierId) {
        return view(supplier(supplierId));
    }

    @Override
    public List<SupplierView> listSuppliers() {
        return repo.listSuppliers().stream().map(SupplierAdminService::view).toList();
    }

    /** 不开事务：校验提供方要经运行时调用接入包（外部调用不在事务内），之后只有一条插入。 */
    @Override
    public long createConnection(SaveConnectionCommand cmd) {
        if (cmd.connectionId() == null || !cmd.connectionId().matches("[A-Za-z0-9._-]{1,64}")) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        SupplierRow s = supplier(cmd.supplierId());
        ConnectionSettings runtime = connections
                .find(cmd.connectionId())
                .filter(c -> s.providerCode().equals(c.provider()))
                .orElseThrow(() -> new BizException(SupplyError.SUP_CONNECTION_NOT_REGISTERED));
        if (repo.findConnectionById(cmd.connectionId()).isPresent()) {
            throw new BizException(SupplyError.SUP_CONNECTION_DUPLICATE);
        }
        try {
            calls.call(s.providerCode(), cmd.connectionId(), null, (p, ctx) -> {
                SupplyProfileValidator.validate(p);
                return null;
            });
        } catch (SpiException e) {
            throw new BizException(SupplyError.SUP_PROVIDER_INVALID);
        }
        long id = ids.nextId();
        Instant now = clock.instant();
        try {
            repo.insertConnection(
                    new ConnectionRow(
                            id,
                            s.id(),
                            cmd.connectionId(),
                            runtime.environment().name(),
                            blankToNull(cmd.credentialRef()),
                            blankToNull(cmd.webhookSecretRef()),
                            cmd.settings() == null || cmd.settings().isEmpty()
                                    ? null
                                    : JSON.writeValueAsString(cmd.settings()),
                            cmd.qpsLimit(),
                            cmd.dailyBudget(),
                            STATUS_ACTIVE,
                            "UNKNOWN",
                            null,
                            null,
                            null,
                            0),
                    cmd.operatorId(),
                    now);
        } catch (DuplicateKeyException e) {
            throw new BizException(SupplyError.SUP_CONNECTION_DUPLICATE);
        }
        return id;
    }

    @Override
    @Transactional
    public void changeConnectionStatus(long connectionRowId, String status, long operatorId) {
        if (!STATUS_ACTIVE.equals(status) && !STATUS_DISABLED.equals(status)) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        repo.findConnection(connectionRowId).orElseThrow(() -> new BizException(SupplyError.SUP_CONNECTION_NOT_FOUND));
        repo.updateConnectionStatus(connectionRowId, status, operatorId, clock.instant());
    }

    @Override
    @Transactional
    public void updateConnection(long connectionRowId, UpdateConnectionCommand cmd, int expectedVersion) {
        repo.findConnection(connectionRowId).orElseThrow(() -> new BizException(SupplyError.SUP_CONNECTION_NOT_FOUND));
        if (!validRef(cmd.credentialRef())
                || !validRef(cmd.webhookSecretRef())
                || (cmd.qpsLimit() != null && (cmd.qpsLimit() < 1 || cmd.qpsLimit() > 10_000))
                || (cmd.dailyBudget() != null && (cmd.dailyBudget() < 0 || cmd.dailyBudget() > 100_000_000))) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        int n = repo.updateConnection(
                connectionRowId,
                blankToNull(cmd.credentialRef()),
                blankToNull(cmd.webhookSecretRef()),
                cmd.settings() == null || cmd.settings().isEmpty() ? null : JSON.writeValueAsString(cmd.settings()),
                cmd.qpsLimit(),
                cmd.dailyBudget(),
                expectedVersion,
                cmd.operatorId(),
                clock.instant());
        if (n == 0) {
            throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
        }
    }

    @Override
    public List<String> availableConnectionIds(long supplierId) {
        SupplierRow s = supplier(supplierId);
        java.util.Set<String> used = repo.registeredConnectionIds();
        return connections.ofProvider(s.providerCode()).stream()
                .filter(id -> !used.contains(id))
                .sorted()
                .toList();
    }

    /** 引用名只是名字（如 Secrets Manager 路径），不是密钥本身：限制字符与长度，空表示清除。 */
    private static boolean validRef(String ref) {
        return ref == null || ref.isBlank() || ref.trim().matches("[A-Za-z0-9/_+=.@:-]{1,255}");
    }

    @Override
    public List<ConnectionView> listConnections(long supplierId) {
        SupplierRow s = supplier(supplierId);
        return repo.listConnections(supplierId).stream()
                .map(c -> connectionView(c, s.providerCode()))
                .toList();
    }

    @Override
    @Transactional
    public long saveCarrierMapping(SaveCarrierMappingCommand cmd) {
        supplier(cmd.supplierId());
        String name = normalizeCarrier(cmd.extCarrierName());
        if (name.isEmpty()
                || name.length() > 64
                || cmd.carrierCode() == null
                || cmd.carrierCode().isBlank()
                || cmd.carrierCode().length() > 32) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return repo.upsertCarrierMapping(
                ids.nextId(),
                cmd.supplierId(),
                name,
                cmd.carrierCode().trim(),
                cmd.active(),
                cmd.operatorId(),
                clock.instant());
    }

    @Override
    public List<CarrierMappingView> listCarrierMappings(long supplierId) {
        return repo.listCarrierMappings(supplierId).stream()
                .map(r ->
                        new CarrierMappingView(r.id(), r.supplierId(), r.extCarrierName(), r.carrierCode(), r.active()))
                .toList();
    }

    /** 承运商名称规范化：去首尾空白、小写。 */
    static String normalizeCarrier(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- 内部

    private SupplierRow supplier(long id) {
        return repo.findSupplier(id).orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
    }

    private static void validate(SaveSupplierCommand cmd) {
        boolean ok = cmd.code() != null
                && cmd.code().trim().matches("[A-Za-z0-9_-]{1,32}")
                && cmd.name() != null
                && !cmd.name().isBlank()
                && cmd.name().length() <= 128
                && cmd.providerCode() != null
                && cmd.providerCode().trim().matches("[a-z0-9-]{1,32}")
                && cmd.fulfillmentModes() != null
                && !cmd.fulfillmentModes().isEmpty()
                && cmd.fulfillmentModes().stream().allMatch(m -> isEnum(FulfillmentMode.class, m))
                && isEnum(PaymentMode.class, cmd.paymentMode())
                && (cmd.defaultShipFrom() == null || cmd.defaultShipFrom().matches("[A-Z]{2}"))
                && cmd.slaDays() >= 0
                && cmd.slaDays() <= 60;
        if (!ok) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }

    private static <E extends Enum<E>> boolean isEnum(Class<E> type, String value) {
        return value != null
                && Arrays.stream(type.getEnumConstants()).anyMatch(e -> e.name().equals(value));
    }

    private static SupplierRow row(long id, SaveSupplierCommand cmd, String status, int version) {
        return new SupplierRow(
                id,
                cmd.code().trim(),
                cmd.name().trim(),
                cmd.providerCode().trim(),
                String.join(",", new TreeSet<>(cmd.fulfillmentModes())),
                cmd.paymentMode(),
                cmd.defaultShipFrom() == null ? "US" : cmd.defaultShipFrom(),
                cmd.warehouseId(),
                cmd.slaDays(),
                cmd.returnAddressId(),
                status,
                version,
                null);
    }

    static SupplierView view(SupplierRow r) {
        Set<String> modes = r.fulfillmentModes() == null || r.fulfillmentModes().isBlank()
                ? Set.of()
                : Arrays.stream(r.fulfillmentModes().split(",")).collect(Collectors.toCollection(LinkedHashSet::new));
        return new SupplierView(
                r.id(),
                r.code(),
                r.name(),
                r.providerCode(),
                modes,
                r.paymentMode(),
                r.defaultShipFrom(),
                r.warehouseId(),
                r.slaDays(),
                r.returnAddressId(),
                r.status(),
                r.version(),
                r.updatedAt());
    }

    @SuppressWarnings("unchecked")
    private static ConnectionView connectionView(ConnectionRow c, String providerCode) {
        Map<String, String> settings =
                c.settingsJson() == null ? Map.of() : (Map<String, String>) JSON.readValue(c.settingsJson(), Map.class);
        return new ConnectionView(
                c.id(),
                c.supplierId(),
                c.connectionId(),
                providerCode,
                c.environment(),
                c.credentialRef(),
                c.webhookSecretRef(),
                settings,
                c.qpsLimit(),
                c.dailyBudget(),
                c.status(),
                c.healthStatus(),
                c.lastHealthAt(),
                c.lastError(),
                c.lastErrorAt(),
                c.version());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
