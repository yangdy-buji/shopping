import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { Action, PageComponent } from "@/lib/trade";
import { hoursText } from "@/lib/opening-hours";
import { FulfillModeSection } from "./fulfill-mode";

/** 结算页的快递 / 到店自提选择（cn-#144）。 */
const store = {
  storeId: "7",
  name: "余杭店",
  state: "浙江省",
  city: "杭州市",
  district: "余杭区",
  line1: "文一西路 1 号",
  phone: "0571-3",
  businessHours: { MONDAY: ["09:00-18:00"], TUESDAY: ["09:00-18:00"], SATURDAY: ["10:00-16:00"] },
  readyAt: "2026-12-28T20:00:00Z",
  selfMaxAmount: { amount: "500.00", currency: "USD" },
};
const component = (d: Record<string, unknown>, actions: string[]): PageComponent => ({
  id: "fulfillMode",
  type: "fulfillMode",
  data: { mode: "DELIVERY", pickupAvailable: true, selfService: true, store, ...d },
  actions: actions.map((type) => ({ type, fixedParams: {}, inputParams: {}, enabled: true })),
});
const apply = vi.fn(async (a: Action[]) => a);

afterEach(() => {
  cleanup();
  apply.mockClear();
});

describe("FulfillModeSection", () => {
  it("后端没给组件时不出现", () => {
    const { container } = render(<FulfillModeSection component={undefined} apply={apply} />);
    expect(container.innerHTML).toBe("");
  });

  it("快递时可切到自提，不显示门店详情", () => {
    render(<FulfillModeSection component={component({}, ["SET_FULFILL_MODE"])} apply={apply} />);
    expect(screen.queryByTestId("pickup-store")).toBeNull();
    fireEvent.click(screen.getByRole("radio", { name: /Store pickup/ }));
    expect(apply).toHaveBeenCalledWith([{ type: "SET_FULFILL_MODE", mode: "PICKUP", storeId: "7" }]);
  });

  it("不能自提时置灰并写原因", () => {
    render(<FulfillModeSection component={component({ pickupAvailable: false, reason: "Not enough stock" }, ["SET_FULFILL_MODE"])} apply={apply} />);
    expect((screen.getByRole("radio", { name: /Not enough stock/ }) as HTMLInputElement).disabled).toBe(true);
  });

  it("有只能自提的商品时没有快递可选，并说明原因", () => {
    render(<FulfillModeSection component={component({ pickupOnly: true }, ["SET_FULFILL_MODE"])} apply={apply} />);
    expect(screen.getAllByRole("radio")).toHaveLength(1);
    expect(screen.getByText(/store pickup only/)).toBeTruthy();
    fireEvent.click(screen.getByRole("radio", { name: /Store pickup/ }));
    expect(apply).toHaveBeenCalledWith([{ type: "SET_FULFILL_MODE", mode: "PICKUP", storeId: "7" }]);
  });

  it("门店有截单时写明可以取消到什么时候", () => {
    render(<FulfillModeSection component={component({ mode: "PICKUP", store: { ...store, cancelUntil: "2026-12-28T15:00:00Z" } }, ["SET_FULFILL_MODE"])} apply={apply} />);
    expect(screen.getByText(/You can cancel until/)).toBeTruthy();
  });

  it("选了自提：显示门店，取货人填好离开输入框才保存，手机号不对时提示", () => {
    render(<FulfillModeSection component={component({ mode: "PICKUP" }, ["SET_FULFILL_MODE", "SET_PICKUP_CONTACT"])} apply={apply} />);
    expect(screen.getByTestId("pickup-store").textContent).toContain("浙江省杭州市余杭区文一西路 1 号");
    fireEvent.change(screen.getByLabelText("Picked up by"), { target: { value: "李四" } });
    const phone = screen.getByLabelText("Mobile number");
    fireEvent.change(phone, { target: { value: "138" } });
    fireEvent.blur(phone);
    expect(screen.getByRole("alert")).toBeTruthy();
    expect(apply).not.toHaveBeenCalled();
    fireEvent.change(phone, { target: { value: "13800975011" } });
    fireEvent.blur(phone);
    expect(apply).toHaveBeenCalledWith([{ type: "SET_PICKUP_CONTACT", contactName: "李四", contactPhone: "13800975011" }]);
  });

  it("营业时间合并相邻且相同的日子，休息日不列", () => {
    expect(hoursText(store.businessHours, (i) => `D${i + 1}`, "-")).toEqual(["D1-D2 09:00-18:00", "D6 10:00-16:00"]);
  });
});
