/** B2B 贸易站买家接口 /api/b2b/v1。设计分页：22-B2B 贸易站（VoyageSeek）§8；16-工程与规范/02-API 与鉴权规范。 */
@org.springframework.modulith.ApplicationModule(
        id = "web-b2b",
        displayName = "B2B 贸易站买家接口 /api/b2b/v1",
        allowedDependencies = {"config :: api", "b2b :: api", "chat :: api", "user :: api"})
package com.yuanyuan.web.b2b;
