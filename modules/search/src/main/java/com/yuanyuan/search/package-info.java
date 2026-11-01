/** 搜索（含 CMS）。设计分页：05-搜索与导购。 */
@org.springframework.modulith.ApplicationModule(
        id = "search",
        displayName = "搜索（含 CMS）",
        allowedDependencies = {"config :: api", "product :: api", "inventory :: api", "promotion :: api"})
package com.yuanyuan.search;
