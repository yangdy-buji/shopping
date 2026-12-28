import { cleanup, render, screen } from "@testing-library/react";
import { createTranslator } from "next-intl";
import { afterEach, describe, expect, it, vi } from "vitest";
import { formatMoney } from "@yuanyuan/api-client";
import enUS from "../../../messages/en-US.json";
import zhCN from "../../../messages/zh-CN.json";
import { siteLocale } from "@/i18n/config";
import { loadMessages, mergeMessages } from "@/i18n/messages";
import { defaultSiteParams, getSiteSettings } from "@/lib/site";
import BusinessLicensePage from "@/app/business-license/page";
import { SiteFooter, psbQueryUrl } from "./site-footer";

/** 中国站 C1-2（变更 cn-#26）：构建期语言、站点参数与页脚备案号。 */
const settings = vi.hoisted(() => ({ value: {} as unknown }));
vi.mock("@/lib/api", () => ({ serverFetchPublic: vi.fn(async () => settings.value) }));
vi.mock("@/components/consent/consent-provider", () => ({ CookieSettingsButton: () => <button type="button">Cookie settings</button> }));

afterEach(cleanup);

type Tree = { [k: string]: string | Tree };

/** 组件测试的取文案函数统一用 en-US（src/test/i18n-setup.ts）；中文文案另用 createTranslator 校验。 */
it("页脚版权行：传了运营主体写主体名，没传写字标（cn-#85）", () => {
  render(<SiteFooter legalPages={false} entityName="杭州共帆科技有限公司" />);
  expect(screen.getByTestId("footer-copyright").textContent).toContain("杭州共帆科技有限公司");
  cleanup();
  render(<SiteFooter legalPages={false} />);
  expect(screen.getByTestId("footer-copyright").textContent).not.toContain("杭州共帆科技有限公司");
});

it("页脚“领券中心”：没有可领的券时不显示（cn-#86）", () => {
  render(<SiteFooter legalPages={false} />);
  expect(document.querySelector('a[href="/coupons"]')).not.toBeNull();
  cleanup();
  render(<SiteFooter legalPages={false} coupons={false} />);
  expect(document.querySelector('a[href="/coupons"]')).toBeNull();
});

function renderFooter(info: Parameters<typeof SiteFooter>[0]["info"]) {
  render(<SiteFooter legalPages={false} info={info} />);
}

describe("站点参数缺省值按构建期语言", () => {
  it("中国站镜像取不到设置时回落中国站口径，不回落美国值", () => {
    expect(defaultSiteParams("zh-CN")).toEqual({
      currency: "CNY", locale: "zh-CN", businessZone: "Asia/Shanghai", country: "CN", returnWindowDays: 7, taxInclusive: true,
      brandWordmark: "vsshop.cn", brandName: "VS Mall",
    });
    expect(defaultSiteParams("en-US")).toMatchObject({ currency: "USD", country: "US", returnWindowDays: 30, taxInclusive: false, brandName: "VS Goods" });
  });

  it("美国站镜像（测试环境缺省 en-US）设置接口失败时仍是美国口径", async () => {
    settings.value = Promise.reject(new Error("down"));
    const s = await getSiteSettings();
    expect(s.site).toMatchObject({ currency: "USD", country: "US", returnWindowDays: 30 });
    expect(s.legal.entityName).toBe("VoyageSeek LLC");
    settings.value = {};
  });

  it("中国站镜像（SHOP_SITE_LOCALE=zh-CN）设置接口失败时整页按中国站口径，主体待配置", async () => {
    vi.stubEnv("SHOP_SITE_LOCALE", "zh-CN");
    vi.resetModules();
    try {
      settings.value = Promise.reject(new Error("down"));
      const { getSiteSettings: load } = await import("@/lib/site");
      const s = await load();
      expect(s.site).toMatchObject({ currency: "CNY", country: "CN", returnWindowDays: 7, taxInclusive: true });
      expect(s.legal.entityName).toBe("");
      expect(s.legal.entityPending).toBe(true);
    } finally {
      settings.value = {};
      vi.unstubAllEnvs();
      vi.resetModules();
    }
  });
});

describe("构建期站点语言", () => {
  it("SHOP_SITE_LOCALE 认识的取原值，空或不认识回退 en-US", () => {
    expect(siteLocale("zh-CN")).toBe("zh-CN");
    expect(siteLocale(" en-US ")).toBe("en-US");
    expect(siteLocale(undefined)).toBe("en-US");
    expect(siteLocale("fr-FR")).toBe("en-US");
  });

  it("zh-CN 文案缺的 key 回退英文", async () => {
    const zh = (await loadMessages("zh-CN")) as unknown as Tree;
    expect(((zh.site as Tree).mobileTabBar as Tree).home).toBe("首页");
    expect((zh.common as Tree).genericError).toBe("出了点问题，请重试。");
    expect(((zh.trade as Tree).wechatPay as Tree).done).toBe("我已付款");
    // C4-2e 起 zh-CN 覆盖全部 key；回退逻辑本身用合并函数验证
    expect(((zh.trade as Tree).cartView as Tree).yourCartIsEmpty).toBe("购物车是空的");
    expect(mergeMessages({ a: { b: "B", c: "C" } }, { a: { b: "乙" } })).toEqual({ a: { b: "乙", c: "C" } });
  });
});

describe("站点设置的站点参数与页脚信息", () => {
  it("读出中国站参数与备案信息；非法币种与国家回退美国站缺省", async () => {
    settings.value = {
      currency: "CNY",
      locale: "zh-CN",
      businessZone: "Asia/Shanghai",
      country: "CN",
      icpNo: " 浙ICP备2026000000号-1 ",
      psbNo: "浙公网安备33010602000000号",
      servicePhone: "400-000-0000",
      serviceHours: "9:00–21:00",
    };
    expect(await getSiteSettings()).toMatchObject({
      site: { currency: "CNY", locale: "zh-CN", businessZone: "Asia/Shanghai", country: "CN" },
      footer: { icpNo: "浙ICP备2026000000号-1", psbNo: "浙公网安备33010602000000号", servicePhone: "400-000-0000", serviceHours: "9:00–21:00" },
    });
    settings.value = { currency: "cny", country: "China", icpNo: "  " };
    expect(await getSiteSettings()).toMatchObject({ site: { currency: "USD", country: "US" }, footer: { icpNo: undefined } });
  });
});

describe("站点登录方式（cn-#27、cn-#28）", () => {
  it("中国站只下发 phone-otp；不认识的值丢掉，为空或缺失回落美国站缺省", async () => {
    settings.value = { loginMethods: ["phone-otp"] };
    expect((await getSiteSettings()).loginMethods).toEqual(["phone-otp"]);
    settings.value = { loginMethods: ["phone-otp", "line", 3] };
    expect((await getSiteSettings()).loginMethods).toEqual(["phone-otp"]);
    settings.value = { loginMethods: ["phone-otp", "wechat"] };
    expect((await getSiteSettings()).loginMethods).toEqual(["phone-otp", "wechat"]);
    settings.value = { loginMethods: [] };
    expect((await getSiteSettings()).loginMethods).toEqual(["email-otp", "google", "apple"]);
    settings.value = {};
    expect((await getSiteSettings()).loginMethods).toEqual(["email-otp", "google", "apple"]);
  });

  it("手机号登录的中文文案", () => {
    const t = createTranslator({ locale: "zh-CN", messages: mergeMessages(enUS as unknown as Tree, zhCN as unknown as Tree), namespace: "account.loginForm" as never }) as unknown as (k: string, v?: Record<string, unknown>) => string;
    expect(t("phone")).toBe("手机号");
    expect(t("continue")).toBe("获取验证码");
    expect(t("resendIn", { seconds: "60" })).toBe("60 秒后可重发");
  });
});

describe("页脚备案号（中国站）", () => {
  it("配置了 ICP 备案号时链接工信部备案系统，公安备案号链接公安备案查询页（cn-#137）", () => {
    renderFooter({ icpNo: "浙ICP备2026000000号-1", psbNo: "浙公网安备33010602000000号" });
    const icp = screen.getByRole("link", { name: "ICP filing number 浙ICP备2026000000号-1" });
    expect(icp.getAttribute("href")).toBe("https://beian.miit.gov.cn/");
    expect(icp.getAttribute("rel")).toContain("noopener");
    const psb = screen.getByRole("link", { name: "Public security filing number 浙公网安备33010602000000号" });
    expect(psb.getAttribute("href")).toBe("https://beian.mps.gov.cn/#/query/webSearch?code=33010602000000");
    expect(psb.getAttribute("rel")).toContain("noopener");
    expect(psb.querySelector("img")?.getAttribute("src")).toBe("/brand/psb-filing.png");
    expect(psbQueryUrl("浙公网安备号")).toBe("https://beian.mps.gov.cn/");
    cleanup();
    renderFooter({ icpNo: "浙ICP备2026000000号-1" });
    expect(document.querySelector('a[href*="beian.mps.gov.cn"]')).toBeNull();
  });

  it("页脚不显示客服电话与服务时间，只留联系入口与客服邮箱（cn-#103）", () => {
    const info = { servicePhone: "400-000-0000", serviceHours: "9:00–21:00" };
    render(<SiteFooter legalPages info={info} contactEmail="kefu@example.cn" />);
    expect(document.body.textContent).not.toContain("400-000-0000");
    expect(document.body.textContent).not.toContain("9:00–21:00");
    expect(screen.queryByTestId("site-filing")).toBeNull();
    expect(document.querySelector('a[href="/contact"]')).toBeTruthy();
    expect(screen.getByTestId("footer-email").getAttribute("href")).toBe("mailto:kefu@example.cn");
    cleanup();
    renderFooter({});
    expect(screen.queryByTestId("footer-email")).toBeNull();
  });

  it("营业执照公示（cn-#114）：页脚只放链接，信用代码不写在页脚；没配信用代码时不显示", () => {
    renderFooter({ businessLicenseCreditCode: "91330106MA2KXXXX0B" });
    expect(screen.getByRole("link", { name: "Business license" }).getAttribute("href")).toBe("/business-license");
    expect(document.body.textContent).not.toContain("91330106MA2KXXXX0B");
    cleanup();
    renderFooter({ icpNo: "浙ICP备2026000000号-1" });
    expect(screen.queryByTestId("business-license")).toBeNull();
  });

  it("营业执照页（cn-#114）：列出已配置的登载项，没配的不显示；没配信用代码时 404", async () => {
    settings.value = {
      country: "CN", legalEntityName: "杭州某某科技有限公司", legalAddress: "杭州市某某路 1 号",
      businessLicenseCreditCode: "91330106MA2KXXXX0B", businessLicenseCompanyType: "有限责任公司", businessLicenseLegalRepresentative: "张三",
    };
    render(await BusinessLicensePage());
    const text = screen.getByTestId("license-details").textContent;
    for (const v of ["杭州某某科技有限公司", "91330106MA2KXXXX0B", "有限责任公司", "张三", "杭州市某某路 1 号"]) expect(text).toContain(v);
    expect(text).not.toContain("Registered capital");
    settings.value = { country: "US" };
    await expect(BusinessLicensePage()).rejects.toThrow();
    settings.value = {};
  });

  it("站点设置的执照链接只认 https", async () => {
    settings.value = { businessLicenseCreditCode: "91330106MA2KXXXX0B", businessLicenseUrl: "javascript:alert(1)" };
    expect((await getSiteSettings()).footer).toMatchObject({ businessLicenseCreditCode: "91330106MA2KXXXX0B", businessLicenseUrl: undefined });
  });

  it("美国站不配置时不显示备案区", () => {
    renderFooter({});
    expect(screen.queryByTestId("site-filing")).toBeNull();
    expect(screen.getByText("Help Center")).toBeTruthy();
  });

  it("中文文案：页脚与底部导航", () => {
    const zh = mergeMessages(enUS as unknown as Tree, zhCN as unknown as Tree);
    const t = createTranslator({ locale: "zh-CN", messages: zh, namespace: "site" as never }) as unknown as (k: string, v?: Record<string, unknown>) => string;
    expect(t("siteFooter.helpCenter")).toBe("帮助中心");
    expect(t("headerActions.cartWithCount", { count: 3 })).toBe("购物车，3 件商品");
  });
});

describe("人民币金额", () => {
  it("zh-CN 下 CNY 显示 ¥ 与两位小数", () => {
    expect(formatMoney({ amount: "1234.50", currency: "CNY" }, "zh-CN")).toBe("¥1,234.50");
  });
});
