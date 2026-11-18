package com.yuanyuan.spi.runtime.fixture;

import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/** 场景包测试用的「取第一个」扩展点（在 com.yuanyuan.spi 下，包也能实现）。 */
@ExtensionPointSpec(policy = ExecutionPolicy.FIRST_MATCH, onFailure = FailureMode.SKIP)
public interface PickOneExt extends ExtensionPoint {
    String pick();
}
