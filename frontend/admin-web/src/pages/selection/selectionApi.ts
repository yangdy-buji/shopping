import { newIdempotencyKey, request } from "@yuanyuan/api-client";

/*
 * 按后端记录类手写（TrendSourceAdminController、TrendSourceAdminApi、SignalImportApi），比生成类型多了枚举与可空的精确写法；
 * 字段与 AdminComponents 生成类型一致：SourcesResponse、SourceView、UpdateSourceRequest、CollectRunView、SignalView、
 * ImportRequest、ImportResult、ImportRow。Instant / LocalDate 为字符串，BigDecimal 为数字。
 */

/** 合规等级：官方接口 / 授权数据服务商（须合同）/ 人工导入（不参与定时采集）。 */
export type Compliance = "OFFICIAL_API" | "LICENSED_VENDOR" | "OPERATOR_IMPORT";

export interface SourceView {
  code: string;
  name: string;
  /** 平台默认提供方（selection 内置），否则是接入包 */
  platformDefault: boolean;
  /** 当前已装配（接入包被停用或加载失败时为 false，配置保留） */
  installed: boolean;
  enabled: boolean;
  capabilities: string[];
  metricTypes: string[];
  compliance: Compliance | string;
  /** 当前能否被定时任务调度（启用、合规允许、合同未过期） */
  schedulable: boolean;
  dataRetentionDays: number;
  attributionRequired: boolean;
  weight: number;
  settings: Record<string, string> | null;
  contractNo?: string | null;
  contractExpiresAt?: string | null;
  /** 合同 30 天内到期 */
  contractExpiringSoon: boolean;
  complianceConfirmedBy?: number | null;
  complianceConfirmedAt?: string | null;
  lastRunAt?: string | null;
  lastStatus?: string | null;
  lastError?: string | null;
  version: number;
}

export interface SourcesResponse {
  /** 总开关 selection.enabled；关闭时后台只读 */
  enabled: boolean;
  sources: SourceView[];
}

export interface UpdateSourceRequest {
  version: number;
  enabled: boolean;
  /** 启用时须为 true（已确认合规等级） */
  complianceConfirmed: boolean;
  weight: number;
  /** 为 null 不改 */
  settings?: Record<string, string> | null;
  contractNo?: string | null;
  contractExpiresAt?: string | null;
}

export interface CollectRunView {
  bizDate: string;
  sourceCode: string;
  /** DISCOVER / VERIFY */
  phase: string;
  /** SUCCEEDED / FAILED / SKIPPED */
  status: string;
  signalCount: number;
  errorKind?: string | null;
  attempts: number;
  startedAt?: string | null;
  finishedAt?: string | null;
}

export interface SignalView {
  id: number;
  sourceCode: string;
  bizDate: string;
  kind: string;
  subject: string;
  metricType: string;
  rawValue?: number | null;
  evidenceUrls: string[];
  observedAt?: string | null;
}

export interface ImportRow {
  keyword: string;
  link?: string | null;
  note?: string | null;
}

/** 逐行（rows）或 CSV 文本（csv）二选一；都给时用 rows。 */
export interface ImportRequest {
  rows?: ImportRow[] | null;
  csv?: string | null;
}

export interface ImportResult {
  received: number;
  imported: number;
  duplicates: number;
  rejected: number;
}

const base = "/api/admin/v1/selection";
const qs = (p: Record<string, string | number | undefined>) =>
  new URLSearchParams(Object.entries(p).filter((e): e is [string, string | number] => e[1] !== undefined && e[1] !== "").map(([k, v]) => [k, String(v)])).toString();

/**
 * 智能选品 · 热度来源（平台 SPI 计划 X1，变更 platform-spi #614）：查看 selection:read，改来源与人工导入 selection:manage。
 * 写操作要求总开关 selection.enabled 打开（关闭时后端 SEL_DISABLED）。
 */
export const selectionApi = {
  sources: () => request<SourcesResponse>(`${base}/sources`),
  updateSource: (code: string, body: UpdateSourceRequest) =>
    request<SourceView>(`${base}/sources/${encodeURIComponent(code)}`, { method: "PUT", body, idempotencyKey: newIdempotencyKey() }),
  runs: (limit?: number) => {
    const q = qs({ limit });
    return request<CollectRunView[]>(`${base}/runs${q ? `?${q}` : ""}`);
  },
  signals: (source?: string, limit?: number) => {
    const q = qs({ source, limit });
    return request<SignalView[]>(`${base}/signals${q ? `?${q}` : ""}`);
  },
  importSignals: (body: ImportRequest) =>
    request<ImportResult>(`${base}/signals/import`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
};
