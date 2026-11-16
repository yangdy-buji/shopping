package com.yuanyuan.user.application;

import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 在 user 模块自己注册员工认证与 Passport 配置：任何角色（web / worker / migrate）都能拿到，不依赖 web-admin 的
 * {@code StaffAuthConfiguration}（两处重复声明时 Spring 只注册一次）。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({StaffAuthProperties.class, PassportProperties.class})
class PassportConfiguration {}
