import { render } from "@testing-library/react";
import { Button, ConfigProvider } from "antd";
import { describe, expect, it } from "vitest";
import { adminTheme } from "./theme";

describe("后台主题的 CSS 变量", () => {
  it("用固定的键，不与页面里其他 antd 实例（浏览器插件）的缺省键相同", () => {
    render(
      <ConfigProvider theme={adminTheme}>
        <Button type="primary">登录</Button>
      </ConfigProvider>,
    );
    const vars = [...document.querySelectorAll("style")].filter((s) =>
      s.textContent?.includes("--ant-color-primary:"),
    );
    expect(vars.map((s) => s.getAttribute("data-token-hash"))).toEqual([
      "shop-admin",
    ]);
    expect(vars[0]?.textContent).not.toContain("css-var-_r_");
  });
});
