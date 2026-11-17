/**
 * 商业能力 SPI 的公共契约（设计：工程与规范“商业能力 SPI 与业务身份规范”）。
 *
 * <p>各能力的契约模块 {@code shop-spi-<能力>} 放在 {@code com.yuanyuan.spi.<能力>} 包下，只依赖 JDK 与本模块；本模块只依赖 JDK 与
 * shop-common-core（Money、Quantity 等值对象）。这里只放四类东西：接口、标准模型（record）、能力枚举、异常分类。
 */
package com.yuanyuan.spi;
