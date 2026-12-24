package com.yuanyuan.user.api;

import java.util.Optional;

/**
 * 邀约内测（中国站 cn-#108）：打开后所有人都能浏览，只有受邀的手机号能注册和下单；已有账号照常登录。开关、名单与公告是运行参数
 * （{@code site.invite-only.*}），后台改了即时生效；缺省关闭，美国站不受影响。
 */
public interface InviteOnlyApi {

    /** 该买家现在能不能下单：没打开邀约内测时都能；打开后只看账号手机号是否在名单里。 */
    boolean canOrder(long userId);

    /** 打开时的公告文案（代替后台“顶部公告”显示）；没打开或文案为空时为空。 */
    Optional<String> notice();
}
