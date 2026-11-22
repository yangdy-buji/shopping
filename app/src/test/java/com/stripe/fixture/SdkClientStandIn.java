package com.stripe.fixture;

/**
 * 架构规则夹具的替身（平台 SPI 计划 MC）：删除旧实现 channel-payment-legacy 后 stripe-java 不在 app 的测试 classpath 上（接入包的 zip 排除了全部
 * 传递依赖），夹具借这个同包名的类证明「平台类不引用 com.stripe..」规则生效。只给 {@code fixture.arch} 引用。
 */
public final class SdkClientStandIn {

    public static SdkClientStandIn options() {
        return new SdkClientStandIn();
    }
}
