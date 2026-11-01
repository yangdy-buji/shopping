package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;

/**
 * 反向事件订阅与 Modulith 循环检测（设计变更 A，已确认采用“事件契约单独成库”）。
 *
 * <p>设计允许“商品 → 库存（同步只读）”且“库存订阅商品的 OfferChanged”。事件若放在发布模块包内，
 * Modulith 把监听计为对发布模块的依赖，构成 product ↔ inventory 循环；事件放在契约库
 * （com.yuanyuan.events.{发布模块}，不属于任何模块）后，监听方只依赖契约库，不再有循环。
 */
class EventCycleProbeTest {

    @Test
    void eventInsidePublisherModuleIsReportedAsCycle() {
        ApplicationModules fixture = ApplicationModules.of("fixture.modulith.eventcycle", ModularityTest.INCLUDE_ALL);
        assertThatThrownBy(fixture::verify).hasMessageContaining("Cycle");
    }

    @Test
    void eventInContractLibraryBreaksTheCycle() {
        ApplicationModules fixture =
                ApplicationModules.of("fixture.modulith.eventcontract", ModularityTest.INCLUDE_ALL);
        assertThatCode(fixture::verify).doesNotThrowAnyException();
        assertThat(fixture.stream()
                        .map(ApplicationModule::getIdentifier)
                        .map(Object::toString)
                        .collect(Collectors.toSet()))
                .containsExactlyInAnyOrder("product", "inventory");
    }
}
