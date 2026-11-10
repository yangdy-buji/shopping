import type { createTranslator, Messages, NamespaceKeys, NestedKeyOf } from "next-intl";

type Namespace = NamespaceKeys<Messages, NestedKeyOf<Messages>>;

/**
 * 某个命名空间的取文案函数类型：lib 里的展示文案函数（状态文案、券面等）由调用方传入
 * useTranslations / getTranslations 取到的 lib.{模块} 命名空间，不在 lib 里写死英文。
 */
export type Translator<NS extends Namespace> = ReturnType<typeof createTranslator<Messages, NS>>;

/** 任意命名空间的取文案函数（只用于按后端码动态取 key 的场景）。 */
export type AnyTranslator = { (key: never, values?: never): string; has(key: never): boolean };

/**
 * 按后端码取展示文案（#299 的展示标签：前端只做 码 → 文案 的映射）：资源里有 `${group}.${code}` 用它，
 * 否则回退 fallback（后端给的英文或码本身，后端新增的码不会显示空白）。
 */
export function codeText(t: AnyTranslator, group: string, code: string | null | undefined, fallback?: string | null): string {
  const key = `${group}.${code}` as never;
  if (code && t.has(key)) return t(key);
  return fallback ?? code ?? "";
}
