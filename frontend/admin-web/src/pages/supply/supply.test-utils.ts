// 供应链后台页面测试的共用数据（平台 SPI 计划 S8）。文件名带 test-utils：文案守护与用例收集都跳过它。
export const session = (permissions: string[]) => ({ path: "/api/admin/v1/session", body: { staffId: "2", displayName: "Ops", permissions } });
export const OPS = ["supply:read", "supply:manage", "supply:operate"];
export const FINANCE = ["supply:read", "settlement:read"];

export const supplier = {
  supplierId: "11",
  code: "ACME",
  name: "Acme Manual",
  providerCode: "manual",
  fulfillmentModes: ["DROPSHIP_TO_CONSUMER"],
  paymentMode: "OFFLINE",
  warehouseId: "900",
  slaDays: 2,
  status: "ACTIVE",
  version: 3,
};
