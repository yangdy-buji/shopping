package com.yuanyuan.spi.runtime.fixture;

import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/** 场景包测试用的「全部执行」扩展点。 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.SKIP)
public interface NoteExt extends ExtensionPoint {
    String note();
}
