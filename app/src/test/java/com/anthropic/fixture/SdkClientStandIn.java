package com.anthropic.fixture;

/**
 * 架构规则夹具的替身（平台 SPI 计划 N1）：Claude SDK 不在 app 的测试 classpath 上（接入包的 zip 排除了全部传递依赖），夹具借这个同包名的类证明
 * 「平台不得引用 com.anthropic..」规则生效。只给 {@code fixture.arch} 引用。
 */
public final class SdkClientStandIn {

    public String send(String prompt) {
        return prompt;
    }
}
