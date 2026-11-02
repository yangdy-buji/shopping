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

const FALLBACK: ErrorBody = {
  code: "COMMON_INTERNAL",
  message: "Something went wrong. Please try again later.",
};

const NETWORK: ErrorBody = {
  code: "COMMON_NETWORK",
  message: "Network error. Please check your connection and try again.",
};

export async function toApiError(res: Response): Promise<ApiError> {
  try {
    const body = (await res.json()) as Partial<ErrorBody>;
    if (body && typeof body.code === "string" && typeof body.message === "string") {
      return new ApiError(res.status, body as ErrorBody);
    }
  } catch {
    // 非 JSON（如网关 502 页面）
  }
  return new ApiError(res.status, { ...FALLBACK, traceId: res.headers.get("x-trace-id") ?? undefined });
}

export function networkError(): ApiError {
  return new ApiError(0, NETWORK);
}
