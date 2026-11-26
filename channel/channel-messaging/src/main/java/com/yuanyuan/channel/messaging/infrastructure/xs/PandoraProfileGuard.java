package com.yuanyuan.channel.messaging.infrastructure.xs;

import com.yuanyuan.mw.loader.profile.Env;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.util.StringUtils;

/**
 * 去掉 Pandora Starter 自动加的 Spring profile（变更 b2b-#40 评审 L2）。Starter 的 {@code ProfileEnvironmentPostProcessor} 不看
 * {@code pandora.enabled}、总会注册，在读取 {@code spring.profiles.active} 之前判断“没有激活的 profile”，于是把 mw 的 envSign（没配时为
 * {@code default}）加成激活的 profile——实测 {@code SPRING_PROFILES_ACTIVE=migrate} 启动后激活的是 {@code default, migrate}，零售同样受影响。
 *
 * <p>这里在配置读完之后（最低优先级）把“等于 envSign、又不是显式要求的”profile 拿掉，并告警。显式要求的（{@code spring.profiles.active} /
 * {@code spring.profiles.include}）一律保留。给 mw 维护方的反馈：Starter 应在 {@code pandora.enabled=false} 时不加 profile，并在
 * ConfigData 之后判断（记在设计变更 b2b-#40）。
 */
public class PandoraProfileGuard implements EnvironmentPostProcessor, Ordered {

    private final Log log;
    private final Supplier<String> envSign;

    public PandoraProfileGuard(DeferredLogFactory logs) {
        this(logs, Env::getEnv);
    }

    PandoraProfileGuard(DeferredLogFactory logs, Supplier<String> envSign) {
        this.log = logs.getLog(PandoraProfileGuard.class);
        this.envSign = envSign;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        String sign = envSign.get();
        if (sign == null || sign.isBlank()) {
            return;
        }
        Set<String> active = new LinkedHashSet<>(Arrays.asList(env.getActiveProfiles()));
        if (!active.contains(sign) || requested(env).contains(sign)) {
            return;
        }
        active.remove(sign);
        env.setActiveProfiles(active.toArray(String[]::new));
        log.warn("Removed Spring profile '" + sign
                + "' auto-activated by the Pandora starter from envSign; active profiles: " + active);
    }

    private static Set<String> requested(ConfigurableEnvironment env) {
        Set<String> out = new LinkedHashSet<>();
        for (String key : new String[] {"spring.profiles.active", "spring.profiles.include"}) {
            out.addAll(StringUtils.commaDelimitedListToSet(env.getProperty(key, "")).stream()
                    .map(String::trim)
                    .toList());
        }
        return out;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
