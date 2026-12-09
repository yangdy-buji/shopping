package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.TrackStatus;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** 未终结轨迹状态的正向列举（变更 iteration-5 #853）：除签收与退回发件人外全部在内，新增状态自动算未终结。 */
class OpenTrackStatusTest {

    @Test
    void everyStatusExceptTheTwoTerminalOnesIsOpen() {
        assertThat(FulfillmentStore.OPEN_TRACK)
                .doesNotContain(TrackStatus.DELIVERED.name(), TrackStatus.RETURN_TO_SENDER.name())
                .hasSize(TrackStatus.values().length - 2)
                .containsAll(Arrays.stream(TrackStatus.values())
                        .filter(t -> t != TrackStatus.DELIVERED && t != TrackStatus.RETURN_TO_SENDER)
                        .map(Enum::name)
                        .toList());
    }
}
