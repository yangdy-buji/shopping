package fixture.outside;

import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/** 不在共享白名单 com.yuanyuan.spi 下的扩展点（场景包不能实现）。 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.SKIP)
public interface OutsideExt extends ExtensionPoint {
    String run();
}
