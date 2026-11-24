import { Input, Tag, Typography } from "antd";
import type { Rule } from "antd/es/form";
import { useId, useState } from "react";
import { t } from "../../i18n";
import type { B2bBilingual, B2bBilingualList } from "./b2bApi";

const GRID = { display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(240px, 1fr))", gap: 12 } as const;

/** 缺一边时的标记：文字“待补”，不只靠颜色。 */
function Missing({ id }: { id: string }) {
  return (
    <Tag id={id} color="warning" style={{ marginTop: 4 }}>
      {t("待补")}
    </Tag>
  );
}

interface BilingualProps {
  label: string;
  value?: B2bBilingual;
  onChange?: (v: { en: string; zh: string }) => void;
  multiline?: boolean;
  rows?: number;
  disabled?: boolean;
}

/**
 * 中英文并排输入（Form.Item 受控组件）：值为 {en, zh}；哪一边为空就在那一边下面标“待补”。
 * 双语内容发布时两边都要有（后端判定），草稿允许缺一边。
 */
export function BilingualInput({ label, value, onChange, multiline, rows = 3, disabled }: BilingualProps) {
  const uid = useId();
  const v = { en: value?.en ?? "", zh: value?.zh ?? "" };
  const side = (lang: "zh" | "en", name: string) => {
    const missingId = `${uid}-${lang}-missing`;
    const missing = !v[lang].trim();
    const props = {
      "aria-label": t("{{label}}（{{lang}}）", { label, lang: name }),
      "aria-describedby": missing ? missingId : undefined,
      value: v[lang],
      disabled,
      onChange: (e: { target: { value: string } }) => onChange?.({ ...v, [lang]: e.target.value }),
    };
    return (
      <div>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {name}
        </Typography.Text>
        {multiline ? <Input.TextArea rows={rows} {...props} /> : <Input {...props} />}
        {missing && <Missing id={missingId} />}
      </div>
    );
  };
  return (
    <div style={GRID}>
      {side("zh", t("中文"))}
      {side("en", "English")}
    </div>
  );
}

const lines = (s: string) => s.split("\n").map((x) => x.trim()).filter(Boolean);

/** 双语列表（卖点、包装等）：每种语言一个多行框，一行一条；缺一边标“待补”。 */
export function BilingualLines({
  label,
  value,
  onChange,
  disabled,
}: {
  label: string;
  value?: B2bBilingualList;
  onChange?: (v: { en: string[]; zh: string[] }) => void;
  disabled?: boolean;
}) {
  const uid = useId();
  const v = { en: value?.en ?? [], zh: value?.zh ?? [] };
  // 原样保留正在输入的空行：只把非空行回传，输入框里的文字另存一份；外部值与它不一致（被改写、重置）时以外部值为准
  const [raw, setRaw] = useState({ en: "", zh: "" });
  const shown = (lang: "zh" | "en") => (lines(raw[lang]).join("\n") === v[lang].join("\n") ? raw[lang] : v[lang].join("\n"));
  const side = (lang: "zh" | "en", name: string) => {
    const missingId = `${uid}-${lang}-missing`;
    const missing = v[lang].length === 0;
    return (
      <div>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {name}
        </Typography.Text>
        <Input.TextArea
          rows={3}
          disabled={disabled}
          aria-label={t("{{label}}（{{lang}}，每行一条）", { label, lang: name })}
          aria-describedby={missing ? missingId : undefined}
          value={shown(lang)}
          onChange={(e) => {
            const next = { en: shown("en"), zh: shown("zh"), [lang]: e.target.value };
            setRaw(next);
            onChange?.({ en: lines(next.en), zh: lines(next.zh) });
          }}
        />
        {missing && <Missing id={missingId} />}
      </div>
    );
  };
  return (
    <div style={GRID}>
      {side("zh", t("中文"))}
      {side("en", "English")}
    </div>
  );
}

/** 双语文本的长度规则：每种语言各自不超过 max 个字符。 */
export const biMax = (max: number): Rule => ({
  validator: (_, v?: B2bBilingual) =>
    (v?.en?.length ?? 0) > max || (v?.zh?.length ?? 0) > max
      ? Promise.reject(new Error(t("每种语言不超过 {{max}} 个字符", { max })))
      : Promise.resolve(),
});

/** 双语列表的规则：最多 items 条，每条不超过 max 个字符。 */
export const linesMax = (items: number, max: number): Rule => ({
  validator: (_, v?: B2bBilingualList) => {
    const all = [...(v?.en ?? []), ...(v?.zh ?? [])];
    if ((v?.en?.length ?? 0) > items || (v?.zh?.length ?? 0) > items) return Promise.reject(new Error(t("每种语言最多 {{items}} 条", { items })));
    if (all.some((x) => x.length > max)) return Promise.reject(new Error(t("每条不超过 {{max}} 个字符", { max })));
    return Promise.resolve();
  },
});
