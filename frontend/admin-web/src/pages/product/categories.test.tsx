import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { attributes, categories, template } from "./fixtures";
import { CategoriesPage, leafTreeData } from "./CategoriesPage";

describe("类目与属性", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("leafTreeData 只让叶子可选", () => {
    const data = leafTreeData(categories);
    expect(data[0].selectable).toBe(false);
    expect(data[0].children?.[0].selectable).toBe(true);
  });

  it("类目树：新建、停用，选中叶子编辑属性模板", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/catalog/categories/11/template", status: 204 },
      { method: "POST", path: "/api/admin/v1/catalog/categories/11/disable", status: 204 },
      { method: "POST", path: "/api/admin/v1/catalog/categories", status: 201, body: { id: "13" } },
      { method: "PUT", path: "/api/admin/v1/catalog/categories/11", status: 204 },
      { path: "/api/admin/v1/catalog/categories/11/template", body: template },
      { path: "/api/admin/v1/catalog/categories", body: categories },
      { path: "/api/admin/v1/catalog/attributes", body: attributes },
    );
    renderPage(<CategoriesPage />);
    expect(await screen.findByText("Snacks（停用）（一期不售：FOOD）")).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "新建一级类目" }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Garden" } });
    fireEvent.change(within(dialog).getByLabelText("默认退货天数"), { target: { value: "30" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/admin/v1/catalog/categories")).toBe(true));
    const created = calls.find((c) => c.method === "POST")!.body as { name: string; defaultReturnPolicy: { returnDays: number } };
    expect(created.name).toBe("Garden");
    expect(created.defaultReturnPolicy.returnDays).toBe(30);

    fireEvent.click(screen.getByText("Window AC"));
    expect(await screen.findByText("属性模板：Appliances > Window AC")).toBeTruthy();
    fireEvent.click(screen.getByLabelText("cooling_btu 可搜索"));
    await pick("添加属性", "Color（color）");
    fireEvent.click(screen.getByRole("button", { name: /保存模板/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/template"))).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toEqual({
      items: [
        { attributeId: "200", required: true, searchable: true, sort: 0 },
        { attributeId: "100", required: false, searchable: false, sort: 1 },
      ],
    });

    fireEvent.click(screen.getByRole("button", { name: /编\s*辑/ }));
    dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path === "/api/admin/v1/catalog/categories/11")).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: /停\s*用/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/disable"))).toBe(true));
  });

  it("删除后台类目与前台类目：先确认；有商品时显示后端原因（变更 iteration-5 #1054）", async () => {
    serve(
      { method: "DELETE", path: "/api/admin/v1/catalog/categories/11", status: 422, body: { code: "PRODUCT_CATEGORY_IN_USE", message: "该类目下还有商品，请先删除商品。" } },
      { method: "DELETE", path: "/api/admin/v1/catalog/frontend-categories/50", status: 204 },
      { path: "/api/admin/v1/catalog/categories/11/template", body: template },
      { path: "/api/admin/v1/catalog/frontend-categories", body: [{ frontendCategoryId: "50", parentId: "0", name: "Cooling", status: "DISABLED", categoryIds: [], children: [] }] },
      { path: "/api/admin/v1/catalog/categories", body: categories },
      { path: "/api/admin/v1/catalog/attributes", body: attributes },
    );
    renderPage(<CategoriesPage />);
    fireEvent.click(await screen.findByText("Window AC"));
    fireEvent.click(screen.getByRole("button", { name: /^删\s*除$/ }));
    expect(await screen.findByText("删除类目 Window AC？")).toBeTruthy();
    expect(calls.some((c) => c.method === "DELETE")).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "确认删除" }));
    expect(await screen.findByText("该类目下还有商品，请先删除商品。")).toBeTruthy();

    fireEvent.click(screen.getByRole("tab", { name: "前台类目" }));
    const row = (await screen.findByText("Cooling")).closest("tr")!;
    fireEvent.click(within(row).getByRole("button", { name: /^删\s*除$/ }));
    expect(await screen.findByText("删除类目 Cooling？")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: "确认删除" }).at(-1)!);
    await waitFor(() => expect(calls.some((c) => c.method === "DELETE" && c.path.endsWith("/frontend-categories/50"))).toBe(true));
  });

  it("类目表单编辑合规标记：带出原值，保存整组（变更 iteration-5 #793）", async () => {
    const withFlags = [{ ...categories[0], children: [{ ...categories[0].children![0], complianceFlags: ["PROP65"] }, categories[0].children![1]] }];
    serve(
      { method: "PUT", path: "/api/admin/v1/catalog/categories/11", status: 204 },
      { method: "POST", path: "/api/admin/v1/catalog/categories", status: 201, body: { id: "13" } },
      { path: "/api/admin/v1/catalog/categories/11/template", body: template },
      { path: "/api/admin/v1/catalog/categories", body: withFlags },
      { path: "/api/admin/v1/catalog/attributes", body: attributes },
    );
    renderPage(<CategoriesPage />);
    fireEvent.click(await screen.findByText("Window AC"));
    fireEvent.click(screen.getByRole("button", { name: /编\s*辑/ }));
    let dialog = await lastDialog();
    expect(within(dialog).getByText("加州 65 号提案警示（PROP65）")).toBeTruthy();
    await pick("合规标记", "电池信息（BATTERIES）", dialog);
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path === "/api/admin/v1/catalog/categories/11")).toBe(true));
    expect((calls.find((c) => c.method === "PUT")!.body as { complianceFlags: string[] }).complianceFlags).toEqual(["PROP65", "BATTERIES"]);

    fireEvent.click(screen.getByRole("button", { name: "新建一级类目" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Garden" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST")).toBe(true));
    expect((calls.find((c) => c.method === "POST")!.body as { complianceFlags: string[] }).complianceFlags).toEqual([]);
  });

  it("中国站生鲜类目：默认退货政策带质量问题时限；美国站仍是不售（cn-#145）", async () => {
    const fresh = [{ ...categories[0], children: [{ ...categories[0].children![0], restrictedType: "PERISHABLE" }, categories[0].children![1]] }];
    const routes = [
      { method: "PUT", path: "/api/admin/v1/catalog/categories/11", status: 204 },
      { path: "/api/admin/v1/catalog/categories/11/template", body: template },
      { path: "/api/admin/v1/catalog/categories", body: fresh },
      { path: "/api/admin/v1/catalog/attributes", body: attributes },
    ];
    serve({ path: "/api/admin/v1/session", body: { staffId: "1", siteCountry: "CN" } }, ...routes);
    const view = renderPage(<CategoriesPage />);
    fireEvent.click(await screen.findByText("Window AC（生鲜）"));
    fireEvent.click(screen.getByRole("button", { name: /编\s*辑/ }));
    const dialog = await lastDialog();
    expect((within(dialog).getByLabelText("质量问题申请时限（小时）") as HTMLInputElement).value).toBe("48");
    expect(within(dialog).queryByLabelText("默认退货天数")).toBeNull();
    fireEvent.change(within(dialog).getByLabelText("质量问题申请时限（小时）"), { target: { value: "24" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toMatchObject({
      restrictedType: "PERISHABLE",
      defaultReturnPolicy: { returnable: false, returnDays: 0, policyVersion: "default", qualityHours: 24 },
    });
    view.unmount();

    serve({ path: "/api/admin/v1/session", body: { staffId: "1", siteCountry: "US" } }, ...routes);
    renderPage(<CategoriesPage />);
    expect(await screen.findByText("Window AC（一期不售：PERISHABLE）")).toBeTruthy();
  });

  it("属性、品牌与前台类目", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/catalog/attributes", status: 201, body: { id: "300" } },
      { method: "PUT", path: "/api/admin/v1/catalog/attributes/100", status: 204 },
      { method: "POST", path: "/api/admin/v1/catalog/brands", status: 201, body: { id: "9" } },
      { method: "PUT", path: "/api/admin/v1/catalog/brands/8", status: 204 },
      { method: "PUT", path: "/api/admin/v1/catalog/frontend-categories/50/bindings", status: 204 },
      { method: "POST", path: "/api/admin/v1/catalog/frontend-categories", status: 201, body: { id: "51" } },
      { path: "/api/admin/v1/catalog/attributes", body: attributes },
      { path: "/api/admin/v1/catalog/brands", body: [{ brandId: "8", name: "Coolio", status: "ENABLED" }] },
      { path: "/api/admin/v1/catalog/frontend-categories", body: [{ frontendCategoryId: "50", parentId: "0", name: "Cooling", status: "ENABLED", categoryIds: ["11"], children: [] }] },
      { path: "/api/admin/v1/catalog/categories", body: categories },
    );
    renderPage(<CategoriesPage />);

    fireEvent.click(screen.getByRole("tab", { name: "属性" }));
    expect(await screen.findByText("cooling_btu")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "新建属性" }));
    let dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("编码"), { target: { value: "material" } });
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Material" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/attributes"))).toBe(true));
    expect(calls.find((c) => c.method === "POST")!.body).toMatchObject({ code: "material", type: "NORMAL", inputType: "TEXT" });
    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ })[0]);
    dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/attributes/100"))).toBe(true));
    expect((calls.find((c) => c.method === "PUT")!.body as { values: string[] }).values).toEqual(["Black", "White"]);

    fireEvent.click(screen.getByRole("tab", { name: "品牌" }));
    expect(await screen.findByText("Coolio")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "新建品牌" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("品牌名"), { target: { value: "Frosty" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/brands"))).toBe(true));
    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ }).at(-1)!);
    dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/brands/8"))).toBe(true));

    fireEvent.click(screen.getByRole("tab", { name: "前台类目" }));
    expect(await screen.findByText("Cooling")).toBeTruthy();
    await screen.findByText("Window AC");
    fireEvent.click(screen.getByRole("button", { name: "新建前台类目" }));
    dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Heating" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/frontend-categories"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /子类目/ }));
    dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    fireEvent.click(screen.getByRole("button", { name: /绑\s*定/ }));
    dialog = await lastDialog();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/bindings"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/bindings"))!.body).toEqual({ categoryIds: ["11"] });
    // 负载高时（并行全量测试）多弹窗流程会超过默认 5 秒
  }, 20_000);

  it("前台类目编辑：显示图标与停用状态，带出原值保存（cn-#61）", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/catalog/frontend-categories/50", status: 204 },
      {
        path: "/api/admin/v1/catalog/frontend-categories",
        body: [{ frontendCategoryId: "50", parentId: "0", name: "Cooling", sort: 3, icon: "https://cdn.test/icon.png", status: "DISABLED", categoryIds: [], children: [] }],
      },
      { path: "/api/admin/v1/catalog/categories", body: categories },
    );
    renderPage(<CategoriesPage />);
    fireEvent.click(screen.getByRole("tab", { name: "前台类目" }));
    expect(await screen.findByText("Cooling")).toBeTruthy();
    expect(screen.getByText("已停用")).toBeTruthy();
    expect(document.querySelector('img[src="https://cdn.test/icon.png"]')).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: /编\s*辑/ }).at(-1)!);
    const dialog = await lastDialog();
    expect(within(dialog).getByText("编辑前台类目")).toBeTruthy();
    expect((within(dialog).getByLabelText("名称") as HTMLInputElement).value).toBe("Cooling");
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Cooling 2" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT" && c.path.endsWith("/frontend-categories/50"))).toBe(true));
    expect(calls.find((c) => c.method === "PUT")!.body).toMatchObject({
      name: "Cooling 2",
      parentId: "0",
      sort: 3,
      icon: "https://cdn.test/icon.png",
      enabled: false,
    });
  }, 20_000);

  it("保存失败时提示后端文案", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/catalog/brands", status: 409, body: { code: "PRODUCT_BRAND_NAME_TAKEN", message: "A brand with this name already exists." } },
      { path: "/api/admin/v1/catalog/brands", body: [] },
      { path: "/api/admin/v1/catalog/categories", body: [] },
    );
    renderPage(<CategoriesPage />);
    expect(await screen.findByText("还没有类目")).toBeTruthy();
    fireEvent.click(screen.getByRole("tab", { name: "品牌" }));
    fireEvent.click(await screen.findByRole("button", { name: "新建品牌" }));
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("品牌名"), { target: { value: "Coolio" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    expect(await screen.findByText("A brand with this name already exists.")).toBeTruthy();
  });
});
