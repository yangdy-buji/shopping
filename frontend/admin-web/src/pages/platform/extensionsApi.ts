import { type AdminComponents, request } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type SpiPackageItem = S["SpiPackageItem"];
export type SpiIdentityItem = S["SpiIdentityItem"];
export type SpiIdentityConfig = S["SpiIdentityConfig"];
export type SpiConfigEntry = S["SpiConfigEntry"];
export type SpiIdentityStatusResult = S["SpiIdentityStatusResult"];

const base = "/api/admin/v1/spi";
const enc = encodeURIComponent;

/**
 * 平台配置 / 扩展与接入（平台 SPI 计划 R6，变更 platform-spi #270–#279）：包列表与启停（spi:read / spi:manage），
 * 业务身份树、合并后的配置（spi:read）与身份的新增、启停（biz-identity:manage）。
 */
export const extensionsApi = {
  packages: () => request<SpiPackageItem[]>(`${base}/packages`),
  disablePackage: (code: string, reason?: string, confirmCode?: string) =>
    request<SpiPackageItem>(`${base}/packages/${enc(code)}/disable`, { method: "POST", body: { reason, confirmCode } }),
  enablePackage: (code: string, reason?: string) =>
    request<SpiPackageItem>(`${base}/packages/${enc(code)}/enable`, { method: "POST", body: { reason } }),
  identities: () => request<SpiIdentityItem[]>(`${base}/biz-identities`),
  identityConfig: (code: string) => request<SpiIdentityConfig>(`${base}/biz-identities/${enc(code)}/config`),
  createIdentity: (code: string, name: string, reason?: string) =>
    request<SpiIdentityItem>(`${base}/biz-identities`, { method: "POST", body: { code, name, reason } }),
  setIdentityStatus: (code: string, active: boolean, version: number, reason?: string) =>
    request<SpiIdentityStatusResult>(`${base}/biz-identities/${enc(code)}/${active ? "enable" : "disable"}`, {
      method: "POST",
      body: { version, reason },
    }),
};
