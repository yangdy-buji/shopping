package com.yuanyuan.plugin.tckbad;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.tck.VersionRanges;
import com.yuanyuan.spi.tckfixture.FixtureProvider;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** 故意违规的提供方（每个只违反一项）。 */
public final class BadProviders {

    private BadProviders() {}

    abstract static class Base implements FixtureProvider {

        private final String code;
        private final String version;
        private final Set<String> capabilities;

        Base(String code, String version, String... capabilities) {
            this.code = code;
            this.version = version;
            this.capabilities = Set.of(capabilities);
        }

        @Override
        public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(code, code, version, capabilities);
        }

        @Override
        public HealthStatus health(CallContext ctx) {
            return HealthStatus.up(Instant.EPOCH);
        }
    }

    /** 声明了 PLACE_ORDER 却没有 orders 端口。 */
    public static final class MissingPort extends Base {
        public MissingPort() {
            super("missing-port", "1.2", "PLACE_ORDER");
        }
    }

    /** 提供了 orders 端口却没声明对应能力。 */
    public static final class UndeclaredPort extends Base {
        public UndeclaredPort() {
            super("undeclared-port", "1.2");
        }

        @Override
        public Optional<OrderPort> orders() {
            return Optional.of(() -> "placed");
        }
    }

    /** 声明了规格之外的能力。 */
    public static final class UnknownCapability extends Base {
        public UnknownCapability() {
            super("unknown-capability", "1.2", "TELEPORT");
        }
    }

    /** 描述里的契约版本比编译所用的契约（1.2）新。 */
    public static final class NewerContractVersion extends Base {
        public NewerContractVersion() {
            super("newer", "1.3");
        }
    }

    /** 描述里的契约主版本不同。 */
    public static final class OtherMajor extends Base {
        public OtherMajor() {
            super("other-major", "2.0");
        }
    }

    /** 与 MissingPort 同 code。 */
    public static final class DuplicateCode extends Base {
        public DuplicateCode() {
            super("missing-port", "1.2", "PLACE_ORDER");
        }
    }

    /** 每次描述都不同。 */
    public static final class Unstable extends Base {
        private final AtomicInteger calls = new AtomicInteger();

        public Unstable() {
            super("unstable", "1.2");
        }

        @Override
        public ProviderDescriptor descriptor() {
            return new ProviderDescriptor("unstable", "call " + calls.incrementAndGet(), "1.2", Set.of());
        }
    }

    /** 描述抛异常。 */
    public static final class Throwing extends Base {
        public Throwing() {
            super("throwing", "1.2");
        }

        @Override
        public ProviderDescriptor descriptor() {
            throw new IllegalStateException("boom");
        }
    }

    /** 用了平台的非共享类（common-core 的 BizException）与 TCK 自己的类。 */
    public static final class UsesPlatform extends Base {
        public UsesPlatform() {
            super("uses-platform", "1.2");
        }

        public void fail() {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }

        public boolean range() {
            return VersionRanges.isValidRange("[1.0,2.0)");
        }
    }

    /** 没有无参构造。 */
    public static final class NoDefaultConstructor extends Base {
        public NoDefaultConstructor(String code) {
            super(code, "1.2");
        }
    }
}
