/**
 * 场景包的公共外形（SPI 规范页「三种包 · 场景包」，平台 SPI 计划 R4）：场景包声明 {@link com.yuanyuan.spi.scene.ScenePlugin} 与场景实现基类
 * {@link com.yuanyuan.spi.scene.SceneExtension}。在共享白名单 {@code com.yuanyuan.spi} 下（包里的类从平台加载这些类）；挂载、启用、排序与冲突校验在
 * shop-spi-runtime。
 */
package com.yuanyuan.spi.scene;
