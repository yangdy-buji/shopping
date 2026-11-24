import { t } from "../../i18n";
import type { B2bListingSave } from "./b2bApi";

type Content = NonNullable<B2bListingSave["content"]>;
export type Lang = "en" | "zh";

/** 一处要写进表单的文字：path 是表单里的字段路径（不含语言），label 是给人看的字段名。 */
export interface Patch {
  path: (string | number)[];
  lang: Lang;
  value: string | string[];
  label: string;
}

export interface MergePlan {
  /** 目标语言还是空的：直接填。 */
  fill: Patch[];
  /** 目标语言已有不同的文字：要问过才能覆盖。 */
  overwrite: Patch[];
}

type TextKey = "title" | "shortText" | "description" | "badge" | "useCases" | "customization" | "moq" | "sample" | "leadTime" | "documents";
type ListKey = "highlights" | "tags" | "customOptions" | "packaging";

const TEXT: [TextKey, () => string][] = [
  ["title", () => t("标题")],
  ["shortText", () => t("短描述")],
  ["description", () => t("描述")],
  ["badge", () => t("角标")],
  ["useCases", () => t("适用场景")],
  ["customization", () => t("定制服务")],
  ["moq", () => t("起订量说明")],
  ["sample", () => t("样品")],
  ["leadTime", () => t("交期")],
  ["documents", () => t("证书与文件")],
];
const LIST: [ListKey, () => string][] = [
  ["highlights", () => t("卖点")],
  ["tags", () => t("标签")],
  ["customOptions", () => t("可定制项")],
  ["packaging", () => t("包装")],
];

const blank = (s?: string) => !s || !s.trim();

/** 逐项比较（字符串或字符串数组），不靠拼接成一个字符串。 */
const same = (a: string | string[] | undefined, b: string | string[] | undefined): boolean => {
  if (Array.isArray(a) || Array.isArray(b)) return Array.isArray(a) && Array.isArray(b) && a.length === b.length && a.every((x, i) => x === b[i]);
  return (a ?? "") === (b ?? "");
};

/** 后端按“四处文字都为空”去掉空规格行，这里用同样的规则对上行号。 */
export const keptSpecIndexes = (specs: Content["specs"]): number[] =>
  (specs ?? []).flatMap((r, i) => ([r.name?.en, r.name?.zh, r.value?.en, r.value?.zh].every(blank) ? [] : [i]));

/**
 * 把翻译草稿（只有目标语言一侧有文字）与表单当前内容对比：目标语言空着的字段直接填，已有不同文字的字段单独列出等确认。
 * 草稿里是空的字段不动（不会用空文字清掉已有内容）。
 */
export function planMerge(current: Content, draft: Content, to: Lang): MergePlan {
  const plan: MergePlan = { fill: [], overwrite: [] };
  const put = (patch: Patch, curEmpty: boolean, same: boolean) => {
    if (curEmpty) plan.fill.push(patch);
    else if (!same) plan.overwrite.push(patch);
  };
  for (const [k, name] of TEXT) {
    const next = (draft[k]?.[to] ?? "").trim();
    if (!next) continue;
    const cur = (current[k]?.[to] ?? "").trim();
    put({ path: [k], lang: to, value: next, label: name() }, !cur, cur === next);
  }
  for (const [k, name] of LIST) {
    const next = draft[k]?.[to] ?? [];
    if (next.length === 0) continue;
    const cur = current[k]?.[to] ?? [];
    put({ path: [k], lang: to, value: next, label: name() }, cur.length === 0, same(cur, next));
  }
  const kept = keptSpecIndexes(current.specs);
  (draft.specs ?? []).forEach((row, n) => {
    const idx = kept[n];
    if (idx === undefined) return;
    for (const f of ["name", "value"] as const) {
      const next = (row[f]?.[to] ?? "").trim();
      if (!next) continue;
      const cur = (current.specs?.[idx]?.[f]?.[to] ?? "").trim();
      const label = f === "name" ? t("规格 {{n}} 名称", { n: idx + 1 }) : t("规格 {{n}} 值", { n: idx + 1 });
      put({ path: ["specs", idx, f], lang: to, value: next, label }, !cur, cur === next);
    }
  });
  return plan;
}

/** 补丁所在字段在某份内容里的某一侧（字符串或列表）。 */
const side = (c: Content, patch: Patch, lang: Lang): string | string[] | undefined => {
  const [k, idx, f] = patch.path as [string, number?, ("name" | "value")?];
  if (k === "specs") return c.specs?.[idx!]?.[f!]?.[lang];
  return (c as unknown as Record<string, { en?: string | string[]; zh?: string | string[] } | undefined>)[k]?.[lang];
};

/**
 * 回复回来时这个补丁还能不能套：点击翻译那一刻的快照与现在的表单比，这一处的原文一侧（规格行是整行的原文）与目标一侧都没变，
 * 才套用；用户在等待期间改过、删过、挪过的不动，免得译文对不上原文。
 */
export function stillApplies(patch: Patch, snapshot: Content, live: Content, from: Lang): boolean {
  if (!same(side(snapshot, patch, patch.lang), side(live, patch, patch.lang))) return false;
  if (patch.path[0] === "specs") {
    const idx = patch.path[1] as number;
    return (["name", "value"] as const).every((f) => same(snapshot.specs?.[idx]?.[f]?.[from], live.specs?.[idx]?.[f]?.[from]));
  }
  return same(side(snapshot, patch, from), side(live, patch, from));
}

/** 后端的字段键（title、highlights、specs.N.name，N 是有文字的规格行的序号）→ 表单里的字段名。 */
export function warningLabel(key: string, snapshot: Content): string {
  const m = /^specs\.(\d+)\.(name|value)$/.exec(key);
  if (m) {
    const row = (keptSpecIndexes(snapshot.specs)[Number(m[1])] ?? Number(m[1])) + 1;
    return m[2] === "name" ? t("规格 {{n}} 名称", { n: row }) : t("规格 {{n}} 值", { n: row });
  }
  const hit = [...TEXT, ...LIST].find(([k]) => k === key);
  return hit ? hit[1]() : key;
}
