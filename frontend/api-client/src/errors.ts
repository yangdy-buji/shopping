/** 统一错误体（API 与鉴权规范 §3）。前端按 code 分支处理，message 可直接展示。 */
export interface ErrorBody {
  code: string;
  message: string;
  details?: Record<string, unknown>;
  traceId?: string;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly details?: Record<string, unknown>;
  readonly traceId?: string;
  /** 429 时服务端 Retry-After 头给出的等待秒数（秒数或 HTTP 日期都换算成秒）；没给或解析不了为 undefined。只供展示与调用方决定，不自动重试。 */
  readonly retryAfterSeconds?: number;

  constructor(status: number, body: ErrorBody, extras: { retryAfterSeconds?: number } = {}) {
    super(body.message);
    this.name = "ApiError";
    this.status = status;
    this.code = body.code;
    this.details = body.details;
    this.traceId = body.traceId;
    this.retryAfterSeconds = extras.retryAfterSeconds;
  }

  get isUnauthenticated(): boolean {
    return this.status === 401;
  }

  /** 字段级校验错误：details.fields = [{ field, message }]。 */
  get fieldErrors(): Record<string, string> {
    const fields = (this.details?.fields ?? []) as Array<{ field: string; message: string }>;
    return Object.fromEntries(fields.map((f) => [f.field, f.message]));
  }
}

/**
 * 展示用错误文案：后端统一错误体的 message 可直接展示（API 与鉴权规范 §3）；非 ApiError（脚本异常等）用调用方给的兜底文案，
 * 不把内部异常信息展示给用户。
 */
export function errorMessage(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

/**
 * 兜底文案（后端没给统一错误体时：网关 502 页面、断网）按请求语言出：中文与后端 messages_zh_CN 的 COMMON_INTERNAL 一致，
 * 其他语言用英文（变更 iteration-5 #780）。
 */
const FALLBACK_TEXTS = {
  en: {
    internal: "Something went wrong. Please try again later.",
    network: "Network error. Please check your connection and try again.",
  },
  zh: {
    internal: "系统异常，请稍后再试。",
    network: "网络异常，请检查网络后重试。",
  },
} as const;

function fallbackTexts(language?: string | null) {
  return language?.toLowerCase().startsWith("zh") ? FALLBACK_TEXTS.zh : FALLBACK_TEXTS.en;
}

/**
 * 解析 Retry-After 头（RFC 9110 §10.2.3）：非负整数秒，或 HTTP 日期（换算成距 now 的秒数，向上取整，已过去的按 0）。
 * 没有或解析不了返回 undefined。
 */
export function parseRetryAfter(value: string | null | undefined, now: number = Date.now()): number | undefined {
  const v = value?.trim();
  if (!v) return undefined;
  if (/^\d+$/.test(v)) return Number(v);
  // 只认带字母的日期写法：Date.parse 对 "1.5"、"-3" 之类也可能给出时间，不能当日期
  if (!/[a-z]/i.test(v)) return undefined;
  const at = Date.parse(v);
  return Number.isNaN(at) ? undefined : Math.max(0, Math.ceil((at - now) / 1000));
}

export async function toApiError(res: Response, language?: string | null): Promise<ApiError> {
  const extras = { retryAfterSeconds: res.status === 429 ? parseRetryAfter(res.headers.get("retry-after")) : undefined };
  try {
    const body = (await res.json()) as Partial<ErrorBody>;
    if (body && typeof body.code === "string" && typeof body.message === "string") {
      return new ApiError(res.status, body as ErrorBody, extras);
    }
  } catch {
    // 非 JSON（如网关 502 页面）
  }
  return invalidBodyError(res, language, extras);
}

/** 响应体不是统一错误体 / 不是合法 JSON 时的兜底错误：保留 HTTP 状态码，文案按请求语言。 */
export function invalidBodyError(res: Response, language?: string | null, extras: { retryAfterSeconds?: number } = {}): ApiError {
  return new ApiError(
    res.status,
    {
      code: "COMMON_INTERNAL",
      message: fallbackTexts(language).internal,
      traceId: res.headers.get("x-trace-id") ?? undefined,
    },
    extras,
  );
}

export function networkError(language?: string | null): ApiError {
  return new ApiError(0, { code: "COMMON_NETWORK", message: fallbackTexts(language).network });
}
