package com.yuanyuan.testplugin.alpha;

import com.yuanyuan.bmf.spec.BizExt;
import com.yuanyuan.spi.testkit.GreetingExt;

/** vsmall.2c 的问候扩展。 */
public class AlphaGreeting extends BizExt implements GreetingExt {

    @Override
    public String greet(String name) {
        return "alpha greets " + name;
    }
}
