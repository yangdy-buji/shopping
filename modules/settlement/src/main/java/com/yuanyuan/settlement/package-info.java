/** 资金与结算。设计分页：09-资金与结算。 */
@org.springframework.modulith.ApplicationModule(
        id = "settlement",
        displayName = "资金与结算",
        allowedDependencies = {"config :: api", "payment :: api"})
package com.yuanyuan.settlement;
