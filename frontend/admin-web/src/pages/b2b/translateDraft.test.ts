import { describe, expect, it } from "vitest";
import { keptSpecIndexes, planMerge } from "./translateDraft";

const bi = (en = "", zh = "") => ({ en, zh });
const list = (en: string[] = [], zh: string[] = []) => ({ en, zh });
const empty = {
  title: bi(),
  shortText: bi(),
  description: bi(),
  badge: bi(),
  highlights: list(),
  tags: list(),
  useCases: bi(),
  specs: [],
  customization: bi(),
  customOptions: list(),
  packaging: list(),
  moq: bi(),
  sample: bi(),
  leadTime: bi(),
  documents: bi(),
};

describe("planMerge", () => {
  it("规格行号按后端的规则跳过全空行，草稿对回正确的行", () => {
    const current = { ...empty, specs: [{ name: bi("", "材质"), value: bi("", "锌") }, { name: bi(), value: bi() }, { name: bi("", "尺寸"), value: bi("", "小") }] };
    expect(keptSpecIndexes(current.specs)).toEqual([0, 2]);
    const draft = { ...empty, specs: [{ name: bi("Material"), value: bi("Zinc") }, { name: bi("Size"), value: bi("Small") }] };
    const plan = planMerge(current, draft, "en");
    expect(plan.fill.map((p) => p.path.join("."))).toEqual(["specs.0.name", "specs.0.value", "specs.2.name", "specs.2.value"]);
    expect(plan.overwrite).toEqual([]);
  });

  it("草稿里的空字段不会清掉已有文字；相同的文字不算覆盖", () => {
    const current = { ...empty, title: bi("Mug", "杯"), shortText: bi("Short", "简") };
    const plan = planMerge(current, { ...empty, title: bi("Mug"), shortText: bi("") }, "en");
    expect(plan.fill).toEqual([]);
    expect(plan.overwrite).toEqual([]);
  });
});
