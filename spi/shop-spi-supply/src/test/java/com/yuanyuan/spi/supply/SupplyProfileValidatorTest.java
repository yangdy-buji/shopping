package com.yuanyuan.spi.supply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class SupplyProfileValidatorTest {

    /** 可配置的假提供方：声明与端口分别给。 */
    private record Fake(
            Set<SupplierCapability> caps,
            Set<String> descriptorCaps,
            Set<PaymentMode> paymentModes,
            Set<EventTopic> topics,
            boolean hasCatalog,
            boolean hasClaims,
            boolean hasPayment,
            boolean hasWebhooks)
            implements SupplierProvider {

        static Fake of(Set<SupplierCapability> caps) {
            return new Fake(caps, names(caps), Set.of(PaymentMode.OFFLINE), Set.of(), false, false, false, false);
        }

        Fake ports(boolean catalog, boolean claims, boolean payment, boolean webhooks) {
            return new Fake(caps, descriptorCaps, paymentModes, topics, catalog, claims, payment, webhooks);
        }

        Fake modes(PaymentMode... modes) {
            return new Fake(
                    caps, descriptorCaps, Set.of(modes), topics, hasCatalog, hasClaims, hasPayment, hasWebhooks);
        }

        Fake topics(EventTopic... t) {
            return new Fake(
                    caps, descriptorCaps, paymentModes, Set.of(t), hasCatalog, hasClaims, hasPayment, hasWebhooks);
        }

        Fake descriptorCaps(Set<String> names) {
            return new Fake(caps, names, paymentModes, topics, hasCatalog, hasClaims, hasPayment, hasWebhooks);
        }

        @Override
        public ProviderDescriptor descriptor() {
            return new ProviderDescriptor("fake", "fake", "1.0", descriptorCaps);
        }

        @Override
        public HealthStatus health(CallContext ctx) {
            return HealthStatus.up(Instant.EPOCH);
        }

        @Override
        public SupplyProfile profile() {
            return new SupplyProfile(
                    caps, Set.of(FulfillmentMode.DROPSHIP_TO_CONSUMER), paymentModes, topics, Duration.ofSeconds(3));
        }

        @Override
        public OrderPort orders() {
            return new OrderPort() {
                @Override
                public SubmitOutcome submit(CallContext ctx, PurchaseOrderRequest req, AdapterState state) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public SupplierOrderView get(CallContext ctx, SupplierOrderRef ref) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public List<SupplierOrderView> getBatch(CallContext ctx, List<SupplierOrderRef> refs) {
                    return List.of();
                }

                @Override
                public Optional<SupplierOrderView> findByExternalRef(CallContext ctx, String purchaseOrderNo) {
                    return Optional.empty();
                }
            };
        }

        @Override
        public Optional<CatalogPort> catalog() {
            return hasCatalog
                    ? Optional.of(new CatalogPort() {
                        @Override
                        public List<SourceCategory> categories(CallContext ctx) {
                            return List.of();
                        }

                        @Override
                        public CatalogPage search(CallContext ctx, CatalogQuery query) {
                            return new CatalogPage(List.of(), 1, false);
                        }

                        @Override
                        public Optional<SourceProduct> getProduct(CallContext ctx, String id) {
                            return Optional.empty();
                        }
                    })
                    : Optional.empty();
        }

        @Override
        public Optional<ClaimPort> claims() {
            return hasClaims ? Optional.of(org.mockito.Mockito.mock(ClaimPort.class)) : Optional.empty();
        }

        @Override
        public Optional<PaymentPort> payment() {
            return hasPayment ? Optional.of((ctx, ref, expected, key) -> null) : Optional.empty();
        }

        @Override
        public Optional<WebhookPort> webhooks() {
            return hasWebhooks ? Optional.of(org.mockito.Mockito.mock(WebhookPort.class)) : Optional.empty();
        }

        static Set<String> names(Set<SupplierCapability> caps) {
            return caps.stream().map(Enum::name).collect(Collectors.toSet());
        }
    }

    @Test
    void aMinimalManualSupplierIsConsistent() {
        Fake manual = Fake.of(
                EnumSet.of(SupplierCapability.ORDER_LOOKUP_BY_EXTERNAL_REF, SupplierCapability.PARTIAL_SHIPMENT));

        assertThat(SupplyProfileValidator.violations(manual)).isEmpty();
        SupplyProfileValidator.validate(manual);
    }

    @Test
    void claimRefundWithoutClaimsPortNamesThePort() {
        Fake p = Fake.of(EnumSet.of(SupplierCapability.CLAIM_REFUND));

        assertThatThrownBy(() -> SupplyProfileValidator.validate(p))
                .isInstanceOfSatisfying(SpiException.class, e -> {
                    assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
                    assertThat(e.reasonCode()).contains(SupplyReasons.PROFILE_INCONSISTENT);
                })
                .hasMessageContaining("CLAIM_REFUND")
                .hasMessageContaining("claims()");
    }

    @Test
    void providedPortsNeedADeclaredCapability() {
        Fake p = Fake.of(EnumSet.noneOf(SupplierCapability.class)).ports(true, true, false, false);

        assertThat(SupplyProfileValidator.violations(p))
                .anyMatch(v -> v.contains("catalog()") && v.contains("CATALOG_SEARCH"))
                .anyMatch(v -> v.contains("claims()"));
    }

    @Test
    void walletStatementNeedsThePaymentPort() {
        // 契约 1.1（platform-spi #904）：声明余额流水就必须提供付款端口
        assertThat(SupplyProfileValidator.violations(Fake.of(EnumSet.of(SupplierCapability.WALLET_STATEMENT))))
                .anyMatch(v -> v.contains("WALLET_STATEMENT") && v.contains("payment()"));
    }

    @Test
    void walletBalanceNeedsThePaymentPortAndThePaymentPortNeedsAPayingMode() {
        assertThat(SupplyProfileValidator.violations(Fake.of(EnumSet.of(SupplierCapability.WALLET_BALANCE))))
                .anyMatch(v -> v.contains("WALLET_BALANCE") && v.contains("payment()"));

        Fake offlineWithPayment =
                Fake.of(EnumSet.noneOf(SupplierCapability.class)).ports(false, false, true, false);
        assertThat(SupplyProfileValidator.violations(offlineWithPayment)).anyMatch(v -> v.contains("PREPAID_WALLET"));

        Fake perOrder = offlineWithPayment.modes(PaymentMode.PAY_PER_ORDER);
        assertThat(SupplyProfileValidator.violations(perOrder))
                .as("1688: pay per order without balance")
                .isEmpty();
    }

    @Test
    void pushTopicsAndWebhooksGoTogether() {
        Fake topicsOnly = Fake.of(EnumSet.noneOf(SupplierCapability.class)).topics(EventTopic.STOCK);
        assertThat(SupplyProfileValidator.violations(topicsOnly)).anyMatch(v -> v.contains("webhooks()"));

        Fake webhooksOnly = Fake.of(EnumSet.noneOf(SupplierCapability.class)).ports(false, false, false, true);
        assertThat(SupplyProfileValidator.violations(webhooksOnly)).anyMatch(v -> v.contains("pushTopics"));

        assertThat(SupplyProfileValidator.violations(webhooksOnly.topics(EventTopic.STOCK)))
                .isEmpty();
    }

    @Test
    void descriptorAndProfileCapabilitiesMustMatch() {
        Fake p = Fake.of(EnumSet.of(SupplierCapability.PARTIAL_SHIPMENT))
                .descriptorCaps(Set.of("PARTIAL_SHIPMENT", "SANDBOX"));

        assertThat(SupplyProfileValidator.violations(p)).anyMatch(v -> v.contains("differ"));
    }
}
