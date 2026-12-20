package com.yuanyuan.fulfillment.application;

import static org.mockito.Mockito.mock;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.fulfillment.infrastructure.CarrierMapper;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemMapper;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentSettingMapper;
import com.yuanyuan.fulfillment.infrastructure.PackageItemMapper;
import com.yuanyuan.fulfillment.infrastructure.PackageMapper;
import com.yuanyuan.fulfillment.infrastructure.PackagingPresetMapper;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressMapper;
import com.yuanyuan.fulfillment.infrastructure.ShippingRuleMapper;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** 单测用的 FulfillmentStore：Mapper 与协作接口全部为 Mockito 替身，事务模板直接执行回调。 */
final class StoreFixture {

    final FulfillmentOrderMapper orders = mock(FulfillmentOrderMapper.class);
    final DeliveryOrderMapper deliveries = mock(DeliveryOrderMapper.class);
    final DeliveryItemMapper deliveryItems = mock(DeliveryItemMapper.class);
    final PackageMapper packages = mock(PackageMapper.class);
    final PackageItemMapper packageItems = mock(PackageItemMapper.class);
    final FulfillmentSettingMapper settings = mock(FulfillmentSettingMapper.class);
    final ShippingRuleMapper rules = mock(ShippingRuleMapper.class);
    final PackagingPresetMapper presets = mock(PackagingPresetMapper.class);
    final CarrierMapper carriers = mock(CarrierMapper.class);
    final ShipFromAddressMapper shipFrom = mock(ShipFromAddressMapper.class);
    final WarehouseAdminApi warehouses = mock(WarehouseAdminApi.class);
    final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    final SecretCipher cipher = mock(SecretCipher.class);
    final AtomicLong seq = new AtomicLong(1000);
    final IdGenerator ids = seq::incrementAndGet;
    final Clock clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
    /** 运行参数：缺省全空（走代码缺省值），测试按需放值。 */
    final java.util.Map<String, String> configValues = new java.util.HashMap<>();

    final SysConfig config = key -> Optional.ofNullable(configValues.get(key));
    final PlatformTransactionManager txManager = new NoopTransactionManager();
    final TransactionTemplate tx = new TransactionTemplate(txManager);
    final FulfillmentStore store = new FulfillmentStore(
            orders,
            deliveries,
            deliveryItems,
            packages,
            packageItems,
            settings,
            rules,
            presets,
            carriers,
            shipFrom,
            warehouses,
            publisher,
            ids,
            clock,
            config,
            cipher);

    /** 不连数据库的事务管理器：回调照常执行，提交 / 回滚为空操作。 */
    static final class NoopTransactionManager implements PlatformTransactionManager {
        @Override
        public org.springframework.transaction.TransactionStatus getTransaction(
                org.springframework.transaction.TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(org.springframework.transaction.TransactionStatus status) {}

        @Override
        public void rollback(org.springframework.transaction.TransactionStatus status) {}
    }
}
