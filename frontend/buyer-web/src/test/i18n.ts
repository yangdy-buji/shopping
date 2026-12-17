import { createTranslator } from "next-intl";
import raw from "../../messages/en-US.json";
import { withBrand } from "@/i18n/messages";
import { DEFAULT_LOCALE } from "@/i18n/config";

const cache = new Map<string, unknown>();

/** 美国站缺省品牌换进文案（与运行时 request.ts 一样，next-intl 拿到的不含 {siteBrand}）。 */
export const messages = withBrand(raw, "VS Goods");

/**
 * 测试用取文案函数：en-US.json 上的 createTranslator（与运行时同一份资源）。按命名空间缓存，
 * 与 next-intl 的 useTranslations 一样返回稳定引用（放进 useEffect 依赖不会每次渲染都触发）。
 */
export function testT(namespace?: string): never {
  const key = namespace ?? "";
  if (!cache.has(key)) cache.set(key, createTranslator({ locale: DEFAULT_LOCALE, messages, namespace: namespace as never }));
  return cache.get(key) as never;
}
