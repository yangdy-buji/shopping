package com.yuanyuan.web.buyer.page;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 组件树契约：组件、操作、层级与消息按协议组装（专题“结算页与购物车组件化协议”§5.2）。 */
class PageViewTest {

    @Test
    void assemblesAComponentTreeAndProviderContext() {
        PageView.ComponentAction changeQty = new PageView.ComponentAction(
                "CHANGE_QTY",
                Map.of("lineKey", "L1"),
                Map.of("qty", new PageView.ParamSpec("INT", 1, 5, List.of(), true)),
                true,
                null);
        PageView.Component line =
                new PageView.Component("line:L1", "line", Map.of("title", "Mug"), List.of(changeQty), "h1");
        PageView page = new PageView(
                "CART",
                null,
                3,
                7,
                Map.of(line.id(), line),
                new PageView.Hierarchy("root", Map.of("root", List.of(line.id()))),
                List.of(new PageView.PageMessage("WARN", "PRICE_CHANGED", "Price changed", line.id())));

        assertThat(page.components().get("line:L1").actions()).singleElement().satisfies(a -> {
            assertThat(a.type()).isEqualTo("CHANGE_QTY");
            assertThat(a.inputParams().get("qty").max()).isEqualTo(5);
        });
        assertThat(page.hierarchy().children().get("root")).containsExactly("line:L1");
        assertThat(page.messages().getFirst().level()).isEqualTo("WARN");

        ComponentProvider.PageContext ctx = new ComponentProvider.PageContext(1L, "en-US", Map.of("newCheckout", true));
        ComponentProvider<String> provider = new ComponentProvider<>() {
            @Override
            public String pageCode() {
                return "CART";
            }

            @Override
            public int order() {
                return 10;
            }

            @Override
            public boolean applies(String result, PageContext c) {
                return c.flags().getOrDefault("newCheckout", false);
            }

            @Override
            public List<PageView.Component> provide(String result, PageContext c) {
                return List.of(line);
            }
        };
        assertThat(provider.applies("r", ctx)).isTrue();
        assertThat(provider.provide("r", ctx)).containsExactly(line);
        assertThat(provider.pageCode() + provider.order()).isEqualTo("CART10");
    }
}
