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

  constructor(status: number, body: ErrorBody) {
    super(body.message);
    this.name = "ApiError";
    this.status = status;
    this.code = body.code;
    this.details = body.details;
    this.traceId = body.traceId;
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

export async function toApiError(res: Response, language?: string | null): Promise<ApiError> {
  try {
    const body = (await res.json()) as Partial<ErrorBody>;
    if (body && typeof body.code === "string" && typeof body.message === "string") {
      return new ApiError(res.status, body as ErrorBody);
    }
  } catch {
    // 非 JSON（如网关 502 页面）
  }
  return new ApiError(res.status, {
    code: "COMMON_INTERNAL",
    message: fallbackTexts(language).internal,
    traceId: res.headers.get("x-trace-id") ?? undefined,
  });
}

export function networkError(language?: string | null): ApiError {
  return new ApiError(0, { code: "COMMON_NETWORK", message: fallbackTexts(language).network });
}
