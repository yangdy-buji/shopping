package com.yuanyuan.spi.testkit;

/** 测试扩展点：实现由业务包按业务身份提供。 */
public interface GreetingExt {

    String greet(String name);
}
