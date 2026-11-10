package fixture.arch.promotion;

import com.yuanyuan.common.ext.Extension;
import fixture.arch.trade.ext.SpecLessPoint;

/** 反例：实现了别的模块的扩展点。 */
@Extension(point = SpecLessPoint.class, match = "*")
public class ForeignImpl implements SpecLessPoint {}
