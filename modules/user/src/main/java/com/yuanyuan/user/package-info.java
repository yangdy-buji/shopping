/** 用户（含风控与审计）。设计分页：01-用户、商家与权限。 */
@org.springframework.modulith.ApplicationModule(
        id = "user",
        displayName = "用户（含风控与审计）",
        allowedDependencies = {
            "config :: api",
            "notification :: api",
            "channel-logistics :: api",
            "channel-open :: api",
            // 地址簿 ZIP 与州一致性校验（ShippingZoneQueryApi.stateOfZip，变更 iteration-5 #732）
            "inventory :: api"
        })
package com.yuanyuan.user;
