import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AlipayNote } from "@/components/trade/alipay";
import { WechatQrPanel } from "@/components/trade/wechat-pay";
import { clientTypeHeader, inWechatBrowser, isMobileBrowser } from "./device";

/** 支付页按设备（C4-2b，cn-#44）：手机浏览器带 X-Client-Type: h5；微信内置浏览器提示用浏览器打开支付宝；手机上扫码的提示。 */
const IPHONE =
  "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148";
const ANDROID_WECHAT =
  "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Mobile Safari/537.36 MicroMessenger/8.0.50";
const MAC =
  "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Safari/605.1.15";

function setUa(ua: string, platform = "", maxTouchPoints = 0) {
  vi.stubGlobal("navigator", { userAgent: ua, platform, maxTouchPoints });
}

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe("设备判定", () => {
  it("手机、平板（含 iPadOS 桌面 UA）是手机浏览器；电脑与服务端渲染不是", () => {
    expect(isMobileBrowser({ userAgent: IPHONE })).toBe(true);
    expect(
      isMobileBrowser({
        userAgent: "Mozilla/5.0 (Linux; HarmonyOS 4.0) AppleWebKit/537.36",
      }),
    ).toBe(true);
    expect(
      isMobileBrowser({
        userAgent: MAC,
        platform: "MacIntel",
        maxTouchPoints: 5,
      }),
    ).toBe(true);
    expect(
      isMobileBrowser({
        userAgent: MAC,
        platform: "MacIntel",
        maxTouchPoints: 0,
      }),
    ).toBe(false);
    expect(isMobileBrowser({})).toBe(false);
    expect(isMobileBrowser(undefined)).toBe(false);
    expect(inWechatBrowser({ userAgent: ANDROID_WECHAT })).toBe(true);
    expect(inWechatBrowser({ userAgent: IPHONE })).toBe(false);
    expect(inWechatBrowser(undefined)).toBe(false);
    expect(clientTypeHeader({ userAgent: IPHONE })).toEqual({
      "X-Client-Type": "h5",
    });
    expect(clientTypeHeader({ userAgent: MAC })).toEqual({
      "X-Client-Type": "web",
    });
  });

  it("缺省读当前浏览器", () => {
    setUa(IPHONE);
    expect(clientTypeHeader()).toEqual({ "X-Client-Type": "h5" });
  });
});

describe("按设备的支付提示", () => {
  it("微信内置浏览器里提示用浏览器打开支付宝；其他浏览器不提示", async () => {
    setUa(ANDROID_WECHAT);
    const { unmount } = render(<AlipayNote />);
    expect(await screen.findByTestId("alipay-wechat-hint")).toBeTruthy();
    unmount();
    setUa(MAC);
    render(<AlipayNote />);
    await waitFor(() => expect(screen.getByTestId("alipay-note")).toBeTruthy());
    expect(screen.queryByTestId("alipay-wechat-hint")).toBeNull();
  });

  it("手机上的微信扫码面板提示截屏识别或改用支付宝", () => {
    setUa(IPHONE);
    const { unmount } = render(
      <WechatQrPanel
        codeUrl="weixin://wxpay/bizpayurl?pr=abc"
        parent="P1"
        onDone={vi.fn()}
      />,
    );
    expect(screen.getByTestId("wechat-mobile-hint")).toBeTruthy();
    unmount();
    setUa(MAC);
    render(
      <WechatQrPanel
        codeUrl="weixin://wxpay/bizpayurl?pr=abc"
        parent="P1"
        onDone={vi.fn()}
      />,
    );
    expect(screen.queryByTestId("wechat-mobile-hint")).toBeNull();
  });

  it("扫码面板显示应付金额与订单号，扫码前可以核对", () => {
    setUa(MAC);
    render(
      <WechatQrPanel
        codeUrl="weixin://wxpay/bizpayurl?pr=abc"
        parent="P213"
        amount={{ amount: "128.00", currency: "USD" }}
        onDone={vi.fn()}
      />,
    );
    const summary = screen.getByTestId("wechat-qr-summary").textContent ?? "";
    expect(summary).toContain("128.00");
    expect(summary).toContain("P213");
  });
});

describe("下单与重新支付带发起端", () => {
  it("手机浏览器提交订单与重新支付都带 X-Client-Type: h5", async () => {
    setUa(IPHONE);
    const seen: { path: string; client: string | null }[] = [];
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string, init: RequestInit) => {
        seen.push({
          path: String(url),
          client: new Headers(init.headers).get("X-Client-Type"),
        });
        return new Response(
          JSON.stringify({
            parentOrderNo: "P1",
            paymentStatus: "REQUIRES_ACTION",
          }),
          {
            status: 200,
            headers: { "content-type": "application/json" },
          },
        );
      }),
    );
    const { tradeApi } = await import("./trade");
    await tradeApi.submit("S1", {
      expectVersion: 1,
      submitToken: "t",
      expectedPayAmount: { amount: "1.00", currency: "CNY" },
      paymentMethod: { methodType: "ALIPAY" },
    });
    await tradeApi.pay("P1", { methodType: "ALIPAY" });
    expect(seen.map((s) => s.client)).toEqual(["h5", "h5"]);
  });
});
