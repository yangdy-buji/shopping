import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { beforeEach, describe, expect, it } from "vitest";
import { calls, lastCall, lastDialog, renderPage, serve, session } from "../test-utils";
import { PayoutAccount } from "./PayoutAccount";

const api = "/api/seller/v1/settlement";
const account = { path: `${api}/payout-account`, body: { available: true, status: "NONE", applyment: true } };
const progress = (over: Record<string, unknown>) => ({
  path: `${api}/applyment`,
  body: { status: "NONE", licenseName: "杭州茶杯有限公司", licenseNumber: "91330110MA00000000", notes: [], banks: ["招商银行", "其他银行"], ...over },
});

beforeEach(() => {
  calls.length = 0;
});

const png = () => new File([new Uint8Array([0x89, 0x50, 0x4e, 0x47])], "id.png", { type: "image/png" });

describe("开通微信支付收款", () => {
  it("填好资料提交：图片先转给微信，长期有效不带截止日期，公司只能用对公账户", async () => {
    serve(session({ siteCountry: "CN" }), account, progress({}), { method: "POST", path: `${api}/applyment/images`, body: { imageId: "m1" } }, { method: "POST", path: `${api}/applyment`, body: { status: "REVIEWING" } });
    renderPage(<PayoutAccount />);
    fireEvent.click(await screen.findByRole("button", { name: "去开通" }));
    const box = within(await lastDialog());
    expect(box.getByText(/91330110MA00000000/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /提交给微信支付/, hidden: true }));
    expect((await box.findAllByText("必填")).length).toBeGreaterThan(5);
    expect(lastCall("POST", "/settlement/applyment")).toBeUndefined();

    for (const input of box.getAllByRole("button", { name: /营业执照照片|身份证/ }).map((b) => b.closest(".ant-upload")!.querySelector("input")!)) fireEvent.change(input, { target: { files: [png()] } });
    await waitFor(() => expect(box.getAllByText("已上传")).toHaveLength(3));
    expect(lastCall("POST", "/settlement/applyment/images")?.body).toEqual({ content: "iVBORw==" });
    const fill = (label: string, value: string) => fireEvent.change(box.getByLabelText(label), { target: { value } });
    fill("执照上的地址", "杭州市余杭区");
    fill("执照有效期开始", "2020-01-01");
    fireEvent.click(box.getAllByRole("checkbox", { name: "长期有效" })[0]!);
    fill("商户简称", "茶杯铺");
    fill("姓名", "张三");
    fill("身份证号", "33010019900101123x");
    fill("身份证有效期开始", "2020-01-01");
    fill("身份证有效期截止", "2040-01-01");
    fill("手机号", "13800001234");
    fill("户名", "杭州茶杯有限公司");
    fireEvent.mouseDown(box.getByRole("combobox"));
    fireEvent.click(await screen.findByTitle("招商银行"));
    fill("开户支行全称", "招商银行杭州支行");
    fill("账号", "123456789");
    fireEvent.click(screen.getByRole("button", { name: /提交给微信支付/, hidden: true }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === `${api}/applyment`)).toBe(true));
    const body = calls.find((c) => c.method === "POST" && c.path === `${api}/applyment`)?.body as Record<string, unknown>;
    expect(body).toMatchObject({ company: true, corporateAccount: true, licenseImage: "m1", idNumber: "33010019900101123X", idTo: "2040-01-01", bank: "招商银行" });
    expect(body).not.toHaveProperty("licenseTo");
    expect(body).not.toHaveProperty("licenseLong");
  });

  it("被驳回时列出原因，可以重新填写", async () => {
    serve(session({ siteCountry: "CN" }), account, progress({ status: "REJECTED", notes: ["id_card_copy：照片模糊"], accountTail: "6789" }));
    renderPage(<PayoutAccount />);
    expect(await screen.findByText("id_card_copy：照片模糊")).toBeTruthy();
    expect(screen.getByText("结算账号尾号 6789")).toBeTruthy();
    expect(screen.getByRole("button", { name: "重新填写" })).toBeTruthy();
  });

  it("待签约时显示二维码，不能再提交", async () => {
    serve(session({ siteCountry: "CN" }), account, progress({ status: "NEED_SIGN", actionUrl: "https://sign.test/1" }));
    const { container } = renderPage(<PayoutAccount />);
    expect(await screen.findByText("审核通过，请签约")).toBeTruthy();
    expect(container.querySelector(".ant-qrcode")).toBeTruthy();
    expect(screen.queryByRole("button", { name: /填写|开通/ })).toBeNull();
  });

  it("不是店长看不到进度；美国站仍去 Stripe 开户", async () => {
    serve(session({ siteCountry: "CN", permissions: ["seller:settlement"] }), account);
    const { unmount } = renderPage(<PayoutAccount />);
    expect(await screen.findByText("微信支付收款由店长开通和查看。")).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith("/applyment"))).toBe(false);
    unmount();
    serve(session(), { path: `${api}/payout-account`, body: { available: true, status: "NONE", applyment: false } });
    renderPage(<PayoutAccount />);
    expect(await screen.findByText("还没有收款账户")).toBeTruthy();
  });
});
