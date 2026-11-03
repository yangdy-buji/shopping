package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.RiskApi.BlockType;
import org.junit.jupiter.api.Test;

/** 合并身份参与关联的类型配置（变更 iteration-4 #393）。 */
class RiskIdentityLinkTypesTest {

    @Test
    void defaultsToAddressDeviceAndCard() {
        assertThat(RiskService.parseLinkTypes("ADDRESS,DEVICE,CARD"))
                .containsExactlyInAnyOrder(BlockType.ADDRESS, BlockType.DEVICE, BlockType.CARD);
    }

    @Test
    void testEnvironmentsCanDropCardAndUnknownValuesAreIgnored() {
        assertThat(RiskService.parseLinkTypes(" address , device "))
                .containsExactlyInAnyOrder(BlockType.ADDRESS, BlockType.DEVICE);
        assertThat(RiskService.parseLinkTypes("ACCOUNT,EMAIL")).isEmpty();
        assertThat(RiskService.parseLinkTypes(null)).isEmpty();
    }
}
