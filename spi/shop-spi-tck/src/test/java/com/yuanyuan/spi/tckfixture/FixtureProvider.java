package com.yuanyuan.spi.tckfixture;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;

/** TCK 夹具契约：两个可选端口。 */
@SpiContract(capability = "fixture", version = "1.2")
public interface FixtureProvider extends CapabilityProvider {

    default Optional<CatalogPort> catalog() {
        return Optional.empty();
    }

    default Optional<OrderPort> orders() {
        return Optional.empty();
    }

    interface CatalogPort {
        String sync();
    }

    interface OrderPort {
        String place();
    }
}
