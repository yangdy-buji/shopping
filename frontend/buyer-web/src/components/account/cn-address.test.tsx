import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { ApiError } from "@yuanyuan/api-client";
import { createTranslator } from "next-intl";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import zhCN from "../../../messages/zh-CN.json";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_PARAMS } from "@/lib/site";
import { formatAddress, formatAddressWithName } from "@/lib/address";
import { AddressForm, emptyAddress, useEmptyAddress } from "./address-form";
import { AddressBook } from "./address-book";

/** 中国站地址表单（C4-2a，变更 cn-#43）：省 / 市 / 区三级联动、手机号、邮编选填，显示按“省市区 + 详细地址”。 */
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));

const REGIONS: Record<
  string,
  { code: string; name: string; level: number; leaf: boolean }[]
> = {
  "": [
    { code: "330000", name: "浙江省", level: 1, leaf: false },
    { code: "110000", name: "北京市", level: 1, leaf: false },
    { code: "440000", name: "广东省", level: 1, leaf: false },
  ],
  "330000": [{ code: "330100", name: "杭州市", level: 2, leaf: false }],
  "330100": [
    { code: "330106", name: "西湖区", level: 3, leaf: true },
    { code: "330110", name: "余杭区", level: 3, leaf: true },
  ],
  "440000": [{ code: "441900", name: "东莞市", level: 2, leaf: true }],
};

const calls: { method: string; path: string; body?: unknown }[] = [];
let verifyBody: unknown;
let geoFails = false;

beforeEach(() => {
  calls.length = 0;
  geoFails = false;
  verifyBody = undefined;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      const method = init?.method ?? "GET";
      const path = String(url);
      const body = init?.body ? JSON.parse(String(init.body)) : undefined;
      calls.push({ method, path, body });
      const json = (b: unknown, status = 200) =>
        new Response(JSON.stringify(b), {
          status,
          headers: { "content-type": "application/json" },
        });
      if (path.startsWith("/api/buyer/v1/geo/regions")) {
        if (geoFails)
          return json({ code: "COMMON_INTERNAL", message: "x" }, 500);
        const parent =
          new URL(path, "http://x").searchParams.get("parent") ?? "";
        return json(REGIONS[parent] ?? []);
      }
      if (path === "/api/buyer/v1/addresses/verify")
        return json(
          verifyBody ?? {
            deliverable: true,
            skipped: false,
            poBox: false,
            military: false,
            suggested: body,
            messages: [],
          },
        );
      if (path === "/api/buyer/v1/addresses" && method === "GET")
        return json([]);
      return json({ code: "COMMON_NOT_FOUND", message: "Not found" }, 404);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const CN = {
  ...DEFAULT_SITE_PARAMS,
  country: "CN",
  currency: "CNY",
  locale: "zh-CN",
  businessZone: "Asia/Shanghai",
};

describe("地址显示", () => {
  it("中国地址按省市区 + 详细地址，直辖市省市同名只写一次；美国地址格式不变", () => {
    expect(
      formatAddress({
        country: "CN",
        region: "浙江省",
        city: "杭州市",
        district: "西湖区",
        line1: "文三路 478 号",
      }),
    ).toBe("浙江省 杭州市 西湖区 文三路 478 号");
    expect(
      formatAddress({
        country: "CN",
        region: "北京市",
        city: "北京市",
        district: "朝阳区",
        line1: "建国路 1 号",
        line2: "2 单元",
      }),
    ).toBe("北京市 朝阳区 建国路 1 号 2 单元");
    expect(
      formatAddressWithName({
        country: "CN",
        receiverName: "张三",
        region: "广东省",
        city: "东莞市",
        line1: "莞城街道 1 号",
      }),
    ).toBe("张三，广东省 东莞市 莞城街道 1 号");
    expect(
      formatAddress({
        country: "US",
        line1: "1 Main St",
        city: "Seattle",
        region: "WA",
        postalCode: "98101",
      }),
    ).toBe("1 Main St, Seattle, WA 98101");
    expect(
      formatAddressWithName({
        country: "US",
        receiverName: "Ann",
        line1: "1 Main St",
        city: "Seattle",
        region: "WA",
        postalCode: "98101",
      }),
    ).toBe("Ann, 1 Main St, Seattle, WA 98101");
    expect(formatAddress(undefined)).toBe("");
    expect(formatAddressWithName(undefined)).toBe("");
  });
});

describe("中国站地址表单", () => {
  it("站点国家为 CN 时新地址是中国地址；缺省（美国站）不变", () => {
    function Probe() {
      return <span>{useEmptyAddress().country}</span>;
    }
    const { unmount } = render(
      <SiteParamsProvider value={CN}>
        <Probe />
      </SiteParamsProvider>,
    );
    expect(screen.getByText("CN")).toBeTruthy();
    unmount();
    render(<Probe />);
    expect(screen.getByText("US")).toBeTruthy();
    expect(emptyAddress("CN")).toMatchObject({
      country: "CN",
      regionCode: "",
      district: "",
    });
  });

  it("省 → 市 → 区依次加载，选到区后保存：校验通过直接按服务端结果保存", async () => {
    const onSave = vi.fn().mockResolvedValue(undefined);
    render(
      <AddressForm
        initial={emptyAddress("CN")}
        ariaLabel="New address"
        onSave={onSave}
        onCancel={vi.fn()}
      />,
    );
    expect(screen.queryByLabelText(/ZIP code/)).toBeNull();
    const province = screen.getByRole("combobox", { name: "Province" });
    await screen.findByRole("option", { name: "浙江省" });
    expect(
      (screen.getByRole("combobox", { name: "City" }) as HTMLSelectElement)
        .disabled,
    ).toBe(true);
    fireEvent.change(province, { target: { value: "330000" } });
    await screen.findByRole("option", { name: "杭州市" });
    fireEvent.change(screen.getByRole("combobox", { name: "City" }), {
      target: { value: "330100" },
    });
    await screen.findByRole("option", { name: "西湖区" });
    fireEvent.change(screen.getByRole("combobox", { name: "District" }), {
      target: { value: "330106" },
    });
    fireEvent.change(screen.getByLabelText(/Recipient/), {
      target: { value: "张三" },
    });
    fireEvent.change(screen.getByLabelText(/Mobile number/), {
      target: { value: "13800138000" },
    });
    fireEvent.change(screen.getByLabelText(/Detailed address/), {
      target: { value: "文三路 478 号" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    await waitFor(() => expect(onSave).toHaveBeenCalled());
    const verify = calls.find(
      (c) => c.path === "/api/buyer/v1/addresses/verify",
    );
    expect(verify?.body).toMatchObject({
      country: "CN",
      region: "浙江省",
      city: "杭州市",
      district: "西湖区",
      regionCode: "330106",
      phone: "13800138000",
      postalCode: "",
    });
    expect(onSave).toHaveBeenCalledWith(
      expect.objectContaining({ regionCode: "330106" }),
      true,
      false,
    );
    expect(
      screen.queryByText("We found a standardized version of your address."),
    ).toBeNull();
  });

  it("没有区一级的市选到市即为末级；换省清空下级", async () => {
    const onSave = vi.fn().mockResolvedValue(undefined);
    render(
      <AddressForm
        initial={emptyAddress("CN")}
        ariaLabel="New address"
        onSave={onSave}
        onCancel={vi.fn()}
      />,
    );
    await screen.findByRole("option", { name: "广东省" });
    fireEvent.change(screen.getByRole("combobox", { name: "Province" }), {
      target: { value: "440000" },
    });
    await screen.findByRole("option", { name: "东莞市" });
    fireEvent.change(screen.getByRole("combobox", { name: "City" }), {
      target: { value: "441900" },
    });
    expect(
      (screen.getByRole("combobox", { name: "District" }) as HTMLSelectElement)
        .disabled,
    ).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    await waitFor(() => expect(onSave).toHaveBeenCalled());
    expect(
      calls.find((c) => c.path === "/api/buyer/v1/addresses/verify")?.body,
    ).toMatchObject({
      region: "广东省",
      city: "东莞市",
      district: "",
      regionCode: "441900",
    });
    fireEvent.change(screen.getByRole("combobox", { name: "Province" }), {
      target: { value: "330000" },
    });
    await screen.findByRole("option", { name: "杭州市" });
    expect(
      (screen.getByRole("combobox", { name: "City" }) as HTMLSelectElement)
        .value,
    ).toBe("");
  });

  it("编辑已有地址按区划码还原省市区；服务端字段错误显示在对应位置", async () => {
    verifyBody = {
      deliverable: false,
      skipped: false,
      poBox: false,
      military: false,
      messages: [],
    };
    const initial = {
      ...emptyAddress("CN"),
      receiverName: "张三",
      phone: "13800138000",
      region: "浙江省",
      city: "杭州市",
      district: "西湖区",
      regionCode: "330106",
      line1: "文三路 478 号",
    };
    const onSave = vi
      .fn()
      .mockRejectedValue(
        new ApiError(400, {
          code: "COMMON_INVALID_ARGUMENT",
          message: "bad",
          details: {
            fields: {
              regionCode: "请选择省、市、区。",
              phone: "请填写 11 位中国大陆手机号。",
            },
          },
        }),
      );
    render(
      <AddressForm
        initial={initial}
        ariaLabel="Edit address"
        onSave={onSave}
        onCancel={vi.fn()}
      />,
    );
    await waitFor(() =>
      expect(
        (
          screen.getByRole("combobox", {
            name: "District",
          }) as HTMLSelectElement
        ).value,
      ).toBe("330106"),
    );
    expect(
      (screen.getByRole("combobox", { name: "Province" }) as HTMLSelectElement)
        .value,
    ).toBe("330000");
    expect(
      (screen.getByRole("combobox", { name: "City" }) as HTMLSelectElement)
        .value,
    ).toBe("330100");
    fireEvent.click(screen.getByRole("button", { name: "Save address" }));
    fireEvent.click(
      await screen.findByRole("button", { name: "Keep as entered" }),
    );
    expect(await screen.findByText("请选择省、市、区。")).toBeTruthy();
    expect(screen.getByText("请填写 11 位中国大陆手机号。")).toBeTruthy();
  });

  it("行政区划接口不可用时下拉为空，不报错", async () => {
    geoFails = true;
    render(
      <AddressForm
        initial={emptyAddress("CN")}
        ariaLabel="New address"
        onSave={vi.fn()}
        onCancel={vi.fn()}
      />,
    );
    await waitFor(() =>
      expect(
        calls.some((c) => c.path.startsWith("/api/buyer/v1/geo/regions")),
      ).toBe(true),
    );
    expect(
      screen.getAllByRole("option", { name: "Select a province" }),
    ).toHaveLength(1);
    expect(screen.getAllByRole("option")).toHaveLength(3);
  });

  it("地址簿在中国站新增地址显示中国表单", async () => {
    render(
      <SiteParamsProvider value={CN}>
        <AddressBook />
      </SiteParamsProvider>,
    );
    fireEvent.click(await screen.findByRole("button", { name: "Add address" }));
    expect(
      await screen.findByRole("combobox", { name: "Province" }),
    ).toBeTruthy();
  });

  it("中文文案齐全", () => {
    const t = createTranslator({
      locale: "zh-CN",
      messages: zhCN,
      namespace: "account.addressBook",
    });
    expect(t("area")).toBe("所在地区");
    expect(t("postalCodeOptional")).toBe("邮政编码（选填）");
    expect(t("use", { suggested: "x" })).toBe("使用 x");
  });
});
