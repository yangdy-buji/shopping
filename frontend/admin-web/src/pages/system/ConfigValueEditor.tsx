import { Alert, Button, Checkbox, DatePicker, Input, InputNumber, Radio, Select, Space, Switch, Tag, Typography } from "antd";
import type { Rule } from "antd/es/form";
import dayjs, { type Dayjs } from "dayjs";
import { useState, type ReactNode } from "react";
import { t as tr } from "../../i18n";
import { LICENSE_SCOPES } from "../agent/agentApi";
import { DIMENSION } from "../selection/selectionUi";

/**
 * 系统参数的取值控件（UX 改造，变更 iteration-5 #800）：按参数类型给控件，不让员工手写 JSON。
 * 所有控件都是受控的 value: string / onChange(string)，提交给后端的仍是原来的字符串（接口与存储格式不变）。
 * JSON 类型：已登记的参数与能推断出形状的（字符串列表、日期列表、键值、对象列表）给结构化编辑；其余只读预览，
 * 另有“高级：编辑 JSON”开关，实时校验，格式不对不能保存。
 */

export const TYPE_LABEL: Record<string, string> = {
  INT: tr("整数"),
  LONG: tr("整数"),
  BOOL: tr("是 / 否"),
  DURATION: tr("时长"),
  JSON: tr("结构化"),
  STRING: tr("文本"),
  DECIMAL: tr("小数"),
};

type Field = { name: string; label: string; type: "text" | "number" | "date" };
type Shape =
  | { kind: "dates" }
  | { kind: "tags" }
  | { kind: "enum"; options: { value: string; label: string }[] }
  | { kind: "rows"; fields: Field[] }
  | { kind: "kv"; fixedKeys?: boolean; sumTo?: number; keyLabel?: (k: string) => string }
  | { kind: "peak" }
  | { kind: "raw" };

const DATE = /^\d{4}-\d{2}-\d{2}$/;

const LICENSE_LABEL: Record<string, string> = {
  SITE: tr("站内商品页"),
  SOCIAL_ORGANIC: tr("社媒发帖"),
  SOCIAL_PAID: tr("社媒广告"),
  FEED: tr("商品 feed"),
};

/** 已登记形状的 JSON 参数（初值为空或结构推断不出时靠这里）。 */
const KNOWN: Record<string, Shape> = {
  "cs.sla.holidays": { kind: "dates" },
  "review.blocked-words": { kind: "tags" },
  "agent.asset.supplier-default-license": {
    kind: "enum",
    options: LICENSE_SCOPES.map((s) => ({ value: s, label: LICENSE_LABEL[s] ?? s })),
  },
  "tax.registered-states": {
    kind: "rows",
    fields: [
      { name: "state", label: tr("州（两位代码）"), type: "text" },
      { name: "effectiveDate", label: tr("生效日期"), type: "date" },
    ],
  },
  "cs.sla.peak": { kind: "peak" },
  "selection.score.weights": { kind: "kv", fixedKeys: true, sumTo: 1, keyLabel: (k) => (DIMENSION[k] ? `${DIMENSION[k]}（${k}）` : k) },
};

const isScalar = (v: unknown) => v === null || ["string", "number", "boolean"].includes(typeof v);
const isPlainObject = (v: unknown): v is Record<string, unknown> => !!v && typeof v === "object" && !Array.isArray(v);

function parse(v?: string): { ok: true; value: unknown } | { ok: false } {
  try {
    return { ok: true, value: JSON.parse(v ?? "") };
  } catch {
    return { ok: false };
  }
}

/** 按参数键与当前值决定编辑形状。 */
export function jsonShape(key: string | undefined, value: string | undefined): Shape {
  const known = key ? KNOWN[key] : undefined;
  if (known) return known;
  const p = parse(value);
  if (!p.ok) return { kind: "raw" };
  const v = p.value;
  if (Array.isArray(v) && v.length) {
    if (v.every((x) => typeof x === "string")) return v.every((x) => DATE.test(x as string)) ? { kind: "dates" } : { kind: "tags" };
    if (v.every((x) => isPlainObject(x) && Object.values(x).every(isScalar))) {
      const names = Array.from(new Set(v.flatMap((x) => Object.keys(x as object))));
      return {
        kind: "rows",
        fields: names.map((name) => {
          const vals = v.map((x) => (x as Record<string, unknown>)[name]).filter((x) => x != null);
          const type = vals.length && vals.every((x) => typeof x === "number") ? "number" : vals.length && vals.every((x) => typeof x === "string" && DATE.test(x)) ? "date" : "text";
          return { name, label: name, type };
        }),
      };
    }
  }
  if (isPlainObject(v) && Object.keys(v).length && Object.values(v).every((x) => typeof x === "string" || typeof x === "number")) return { kind: "kv" };
  return { kind: "raw" };
}

/** 当前值是否符合结构化形状（不符合时只能用高级 JSON 编辑）。 */
function fits(shape: Shape, value: string | undefined): boolean {
  if (shape.kind === "raw") return false;
  const p = parse(value);
  if (!p.ok) return false;
  const v = p.value;
  switch (shape.kind) {
    case "dates":
    case "tags":
      return Array.isArray(v) && v.every((x) => typeof x === "string");
    case "enum":
      return Array.isArray(v) && v.every((x) => shape.options.some((o) => o.value === x));
    case "rows":
      return Array.isArray(v) && v.every((x) => isPlainObject(x) && Object.keys(x).every((k) => shape.fields.some((f) => f.name === k)));
    case "kv":
      return isPlainObject(v) && Object.values(v).every((x) => typeof x === "string" || typeof x === "number");
    case "peak":
      return (
        isPlainObject(v) &&
        Object.keys(v).every((k) => k === "multiplier" || k === "windows") &&
        (v.windows === undefined || (Array.isArray(v.windows) && v.windows.every((w) => isPlainObject(w) && Object.keys(w).every((k) => k === "from" || k === "to"))))
      );
  }
}

/** 表单校验：JSON 解析与形状约束（实时，格式不对不能保存）。 */
export function configValueRules(valueType: string | undefined, key: string | undefined, original: string | undefined): Rule[] {
  const check = (msg: string) => (ok: boolean) => (ok ? Promise.resolve() : Promise.reject(new Error(msg)));
  return [
    {
      validator: (_, raw?: string) => {
        const v = raw ?? "";
        if (v === "") return Promise.resolve();
        switch (valueType) {
          case "INT":
          case "LONG":
            return check(tr("请填写整数"))(/^-?\d+$/.test(v));
          case "DECIMAL":
            return check(tr("请填写非负数字，如 10.00"))(/^\d+(\.\d+)?$/.test(v));
          case "BOOL":
            return check(tr("请选择是或否"))(v === "true" || v === "false");
          case "DURATION":
            return check(tr("时长格式不正确，如 P7D（7 天）、PT30M（30 分钟）"))(/^P(?!$)(\d+Y)?(\d+M)?(\d+W)?(\d+D)?(T(?=\d)(\d+H)?(\d+M)?(\d+(\.\d+)?S)?)?$/.test(v));
          case "JSON": {
            const p = parse(v);
            if (!p.ok) return Promise.reject(new Error(tr("JSON 格式不正确，请检查括号、引号与逗号")));
            const shape = jsonShape(key, original);
            if (shape.kind === "kv" && isPlainObject(p.value)) {
              const entries = Object.entries(p.value);
              if (entries.some(([k]) => k.trim() === "")) return Promise.reject(new Error(tr("键名不能为空")));
              if (entries.some(([, x]) => x === null || x === "")) return Promise.reject(new Error(tr("请填写全部取值")));
              if (shape.sumTo != null) {
                const sum = entries.reduce((s, [, x]) => s + Number(x), 0);
                if (Math.abs(sum - shape.sumTo) > 1e-6) return Promise.reject(new Error(tr("各项之和须为 {{target}}，当前为 {{sum}}", { target: shape.sumTo, sum: Number(sum.toFixed(6)) })));
              }
            }
            if (shape.kind === "rows" && Array.isArray(p.value)) {
              if (p.value.some((r) => isPlainObject(r) && shape.fields.some((f) => r[f.name] == null || r[f.name] === "")))
                return Promise.reject(new Error(tr("请填写每一行的全部字段")));
            }
            if (shape.kind === "peak" && isPlainObject(p.value)) {
              const ws = (p.value.windows ?? []) as Record<string, unknown>[];
              if (ws.some((w) => !w.from || !w.to)) return Promise.reject(new Error(tr("请填写每个时间窗的开始与结束日期")));
              if (ws.some((w) => String(w.from) > String(w.to))) return Promise.reject(new Error(tr("时间窗的开始日期不能晚于结束日期")));
            }
            return Promise.resolve();
          }
          default:
            return Promise.resolve();
        }
      },
    },
  ];
}

type Props = { id?: string; value?: string; onChange?: (v: string) => void; valueType?: string; configKey?: string; original?: string };

/** 参数取值控件（Form.Item 子元素）。 */
export function ConfigValueEditor({ id, value, onChange, valueType, configKey, original }: Props) {
  const set = (v: string) => onChange?.(v);
  switch (valueType) {
    case "BOOL":
      return (
        <Radio.Group
          id={id}
          value={value}
          onChange={(e) => set(e.target.value)}
          options={[
            { value: "true", label: tr("是（开启）") },
            { value: "false", label: tr("否（关闭）") },
          ]}
        />
      );
    case "INT":
    case "LONG":
      return <InputNumber id={id} stringMode precision={0} style={{ width: 240 }} value={value || null} onChange={(v) => set(v == null ? "" : String(v))} />;
    case "DECIMAL":
      return <InputNumber id={id} stringMode min="0" style={{ width: 240 }} value={value || null} onChange={(v) => set(v == null ? "" : String(v))} />;
    case "DURATION":
      return <DurationInput id={id} value={value} onChange={set} />;
    case "JSON":
      return <JsonValueEditor id={id} value={value} onChange={set} shape={jsonShape(configKey, original ?? value)} />;
    default:
      return <Input id={id} value={value} onChange={(e) => set(e.target.value)} />;
  }
}

const DURATION_UNITS = [
  { value: "D", label: tr("天") },
  { value: "H", label: tr("小时") },
  { value: "M", label: tr("分钟") },
  { value: "S", label: tr("秒") },
];

/** ISO-8601 时长：常见的单一单位（P7D、PT30M）用数字 + 单位；组合写法（如 P1DT2H）退回文本框。 */
function DurationInput({ id, value, onChange }: { id?: string; value?: string; onChange: (v: string) => void }) {
  const m = /^P(\d+)D$/.exec(value ?? "") ?? /^PT(\d+)([HMS])$/.exec(value ?? "");
  const simple = !value || !!m;
  const [unit, setUnit] = useState<string>(m ? (m[2] ?? "D") : "D");
  const n = m ? m[1] : "";
  const emit = (num: string, u: string) => onChange(num === "" ? "" : u === "D" ? `P${num}D` : `PT${num}${u}`);
  if (!simple) {
    return (
      <Space direction="vertical" style={{ width: "100%" }}>
        <Input id={id} value={value} onChange={(e) => onChange(e.target.value)} />
        <Typography.Text type="secondary">{tr("ISO-8601 时长，如 P7D（7 天）、PT30M（30 分钟）")}</Typography.Text>
      </Space>
    );
  }
  return (
    <Space.Compact>
      <InputNumber id={id} min={0} precision={0} style={{ width: 160 }} value={n === "" ? null : Number(n)} onChange={(v) => emit(v == null ? "" : String(v), unit)} />
      <Select
        aria-label={tr("时长单位")}
        style={{ width: 100 }}
        value={unit}
        options={DURATION_UNITS}
        onChange={(u) => {
          setUnit(u);
          emit(n, u);
        }}
      />
    </Space.Compact>
  );
}

/** JSON 取值：结构化编辑或只读预览 +“高级：编辑 JSON”。 */
function JsonValueEditor({ id, value, onChange, shape }: { id?: string; value?: string; onChange: (v: string) => void; shape: Shape }) {
  const structured = shape.kind !== "raw";
  const [advanced, setAdvanced] = useState(() => structured && !fits(shape, value) && value !== "" && value != null);
  const [round, setRound] = useState(0);
  const canStructure = structured && fits(shape, value);
  const p = parse(value);
  let body: ReactNode;
  if (advanced) {
    body = <Input.TextArea id={id} rows={8} value={value} onChange={(e) => onChange(e.target.value)} style={{ fontFamily: "monospace" }} />;
  } else if (!structured) {
    body = (
      <pre id={id} style={{ maxHeight: 280, overflow: "auto", margin: 0, padding: 12, background: "#F7F8FA", borderRadius: 8, fontSize: 12 }}>
        {p.ok ? JSON.stringify(p.value, null, 2) : value || tr("（空）")}
      </pre>
    );
  } else {
    body = <StructuredEditor key={round} id={id} shape={shape} value={value} onChange={onChange} />;
  }
  return (
    <Space direction="vertical" size={8} style={{ width: "100%" }}>
      {body}
      <Space size={8}>
        <Switch
          size="small"
          checked={advanced}
          aria-label={tr("高级：编辑 JSON")}
          disabled={advanced && structured && !canStructure}
          onChange={(on) => {
            setAdvanced(on);
            setRound((r) => r + 1);
          }}
        />
        <Typography.Text type="secondary">{tr("高级：编辑 JSON")}</Typography.Text>
      </Space>
      {advanced && structured && !canStructure && p.ok && (
        <Alert type="warning" showIcon message={tr("当前内容含表单不支持的写法，只能用 JSON 编辑。")} />
      )}
    </Space>
  );
}

function StructuredEditor({ id, shape, value, onChange }: { id?: string; shape: Shape; value?: string; onChange: (v: string) => void }) {
  const p = parse(value);
  const v = p.ok ? p.value : undefined;
  const emit = (x: unknown) => onChange(JSON.stringify(x));
  switch (shape.kind) {
    case "tags":
      return (
        <Select
          id={id}
          mode="tags"
          open={false}
          tokenSeparators={[",", "，", "\n"]}
          style={{ width: "100%" }}
          placeholder={tr("输入后回车添加，可一次粘贴多个（逗号分隔）")}
          value={(v as string[] | undefined) ?? []}
          onChange={(xs: string[]) => emit(xs.map((x) => x.trim()).filter(Boolean))}
        />
      );
    case "enum":
      return (
        <div id={id}>
          <Checkbox.Group options={shape.options} value={(v as string[] | undefined) ?? []} onChange={(xs) => emit(shape.options.map((o) => o.value).filter((o) => xs.includes(o)))} />
        </div>
      );
    case "dates":
      return <DateList id={id} dates={(v as string[] | undefined) ?? []} onChange={emit} />;
    case "rows":
      return <RowsEditor id={id} fields={shape.fields} rows={(v as Record<string, unknown>[] | undefined) ?? []} onChange={emit} />;
    case "kv":
      return <KvEditor id={id} shape={shape} initial={(v as Record<string, string | number> | undefined) ?? {}} onChange={emit} />;
    case "peak": {
      const obj = (v as { multiplier?: number; windows?: Record<string, unknown>[] } | undefined) ?? {};
      return (
        <Space direction="vertical" size={12} style={{ width: "100%" }}>
          <Space>
            <span>{tr("时限倍数")}</span>
            <InputNumber id={id} min={1} step={0.5} value={obj.multiplier ?? null} onChange={(m) => emit({ ...obj, multiplier: m ?? undefined })} suffix={tr("倍")} />
          </Space>
          <RowsEditor
            fields={[
              { name: "from", label: tr("开始日期"), type: "date" },
              { name: "to", label: tr("结束日期"), type: "date" },
            ]}
            rows={obj.windows ?? []}
            onChange={(windows) => emit({ ...obj, windows })}
            addText={tr("添加时间窗")}
          />
        </Space>
      );
    }
    default:
      return null;
  }
}

function DateList({ id, dates, onChange }: { id?: string; dates: string[]; onChange: (v: string[]) => void }) {
  return (
    <Space direction="vertical" size={8} style={{ width: "100%" }}>
      <DatePicker
        id={id}
        placeholder={tr("选择日期添加")}
        value={null}
        onChange={(d: Dayjs | null) => {
          if (!d) return;
          const s = d.format("YYYY-MM-DD");
          if (!dates.includes(s)) onChange([...dates, s].sort());
        }}
      />
      <div>
        {dates.length === 0 ? (
          <Typography.Text type="secondary">{tr("暂无日期")}</Typography.Text>
        ) : (
          dates.map((d) => (
            <Tag key={d} closable onClose={() => onChange(dates.filter((x) => x !== d))} style={{ marginBottom: 4 }}>
              {d}
            </Tag>
          ))
        )}
      </div>
    </Space>
  );
}

function RowsEditor({ id, fields, rows, onChange, addText }: { id?: string; fields: Field[]; rows: Record<string, unknown>[]; onChange: (v: Record<string, unknown>[]) => void; addText?: string }) {
  const update = (i: number, name: string, val: unknown) => onChange(rows.map((r, j) => (j === i ? { ...r, [name]: val } : r)));
  return (
    <Space direction="vertical" size={8} style={{ width: "100%" }} id={id}>
      {rows.map((r, i) => (
        <Space key={i} wrap>
          {fields.map((f) =>
            f.type === "date" ? (
              <DatePicker
                key={f.name}
                aria-label={f.label}
                placeholder={f.label}
                value={typeof r[f.name] === "string" && DATE.test(r[f.name] as string) ? dayjs(r[f.name] as string) : null}
                onChange={(d) => update(i, f.name, d ? d.format("YYYY-MM-DD") : "")}
              />
            ) : f.type === "number" ? (
              <InputNumber key={f.name} aria-label={f.label} placeholder={f.label} value={(r[f.name] as number | undefined) ?? null} onChange={(n) => update(i, f.name, n)} />
            ) : (
              <Input key={f.name} aria-label={f.label} placeholder={f.label} style={{ width: 200 }} value={(r[f.name] as string | undefined) ?? ""} onChange={(e) => update(i, f.name, e.target.value)} />
            ),
          )}
          <Button type="link" size="small" danger onClick={() => onChange(rows.filter((_, j) => j !== i))}>
            {tr("删除")}
          </Button>
        </Space>
      ))}
      <Button size="small" onClick={() => onChange([...rows, Object.fromEntries(fields.map((f) => [f.name, f.type === "number" ? null : ""]))])}>
        {addText ?? tr("添加一行")}
      </Button>
    </Space>
  );
}

type KvRow = { k: string; v: string | number | null };

/** 键值对：每项的取值保持原来的类型（数字还是文本），回写时不改变。 */
function KvEditor({ id, shape, initial, onChange }: { id?: string; shape: Extract<Shape, { kind: "kv" }>; initial: Record<string, string | number>; onChange: (v: Record<string, string | number | null>) => void }) {
  const [rows, setRows] = useState<KvRow[]>(() => Object.entries(initial).map(([k, v]) => ({ k, v })));
  const numeric = rows.length ? rows.every((r) => typeof r.v === "number" || r.v === null) : true;
  const dup = rows.map((r) => r.k).filter((k, i, a) => k && a.indexOf(k) !== i);
  const change = (next: KvRow[]) => {
    setRows(next);
    onChange(Object.fromEntries(next.map((r) => [r.k, r.v])));
  };
  const sum = shape.sumTo != null ? rows.reduce((s, r) => s + Number(r.v ?? 0), 0) : undefined;
  return (
    <Space direction="vertical" size={8} style={{ width: "100%" }} id={id}>
      {rows.map((r, i) => (
        <Space key={i} wrap>
          {shape.fixedKeys ? (
            <span style={{ display: "inline-block", minWidth: 160 }}>{shape.keyLabel?.(r.k) ?? r.k}</span>
          ) : (
            <Input aria-label={tr("键")} placeholder={tr("键")} style={{ width: 200 }} value={r.k} status={dup.includes(r.k) ? "error" : undefined} onChange={(e) => change(rows.map((x, j) => (j === i ? { ...x, k: e.target.value } : x)))} />
          )}
          {typeof r.v === "number" || (r.v === null && numeric) ? (
            <InputNumber aria-label={tr("值")} placeholder={tr("值")} style={{ width: 160 }} value={r.v} onChange={(n) => change(rows.map((x, j) => (j === i ? { ...x, v: n } : x)))} />
          ) : (
            <Input aria-label={tr("值")} placeholder={tr("值")} style={{ width: 200 }} value={r.v ?? ""} onChange={(e) => change(rows.map((x, j) => (j === i ? { ...x, v: e.target.value } : x)))} />
          )}
          {!shape.fixedKeys && (
            <Button type="link" size="small" danger onClick={() => change(rows.filter((_, j) => j !== i))}>
              {tr("删除")}
            </Button>
          )}
        </Space>
      ))}
      {!shape.fixedKeys && (
        <Button size="small" onClick={() => change([...rows, { k: "", v: numeric ? null : "" }])}>
          {tr("添加一项")}
        </Button>
      )}
      {dup.length > 0 && <Typography.Text type="danger">{tr("键重复：{{keys}}，请改成不同的键", { keys: Array.from(new Set(dup)).join("、") })}</Typography.Text>}
      {sum != null && <Typography.Text type="secondary">{tr("合计 {{sum}}（须为 {{target}}）", { sum: Number(sum.toFixed(6)), target: shape.sumTo })}</Typography.Text>}
    </Space>
  );
}

const RULE_KEYS = ["envs", "userIds", "sellerIds", "percentage"];
const ENV_OPTIONS = [
  { value: "dev", label: "dev" },
  { value: "staging", label: "staging" },
  { value: "prod", label: "prod" },
];

/** 用户 / 商家 ID 是 19 位的 Long，超过 JS 安全整数：全程按数字字符串处理，写回时不加引号、不经 Number。 */
type FlagRule = { envs?: string[]; userIds?: string[]; sellerIds?: string[]; percentage?: number };

/** 解析前把 userIds / sellerIds 数组里的整数加上引号，避免 JSON.parse 丢精度。 */
function parseRuleJson(raw: string) {
  const quoted = raw.replace(/("(?:userIds|sellerIds)"\s*:\s*\[)([^\]]*)(\])/g, (_, a: string, body: string, c: string) =>
    a + body.split(",").map((x) => (/^\s*-?\d+(\.\d+)?\s*$/.test(x) ? `"${x.trim()}"` : x)).join(",") + c,
  );
  return parse(quoted);
}

/** 按字段顺序拼回规则 JSON（ID 不加引号）。 */
export function serializeRule(r: FlagRule): string {
  const parts: string[] = [];
  if (r.envs?.length) parts.push(`"envs":${JSON.stringify(r.envs)}`);
  if (r.userIds?.length) parts.push(`"userIds":[${r.userIds.join(",")}]`);
  if (r.sellerIds?.length) parts.push(`"sellerIds":[${r.sellerIds.join(",")}]`);
  if (r.percentage != null) parts.push(`"percentage":${r.percentage}`);
  return parts.length ? `{${parts.join(",")}}` : "";
}

function parseRule(raw?: string): FlagRule | null | undefined {
  if (!raw || !raw.trim()) return undefined;
  const p = parseRuleJson(raw);
  if (!p.ok || !isPlainObject(p.value) || !Object.keys(p.value).every((k) => RULE_KEYS.includes(k))) return null;
  return p.value as FlagRule;
}

/** 灰度规则的中文摘要（表格里显示），解析不了时原样显示。 */
export function describeRules(raw?: string): ReactNode {
  const r = parseRule(raw);
  if (r === undefined) return <Tag>{tr("全量")}</Tag>;
  if (r === null) return <code>{raw}</code>;
  const parts: string[] = [];
  if (r.envs?.length) parts.push(tr("环境：{{envs}}", { envs: r.envs.join("、") }));
  if (r.userIds?.length) parts.push(tr("指定用户 {{n}} 个", { n: r.userIds.length }));
  if (r.sellerIds?.length) parts.push(tr("指定商家 {{n}} 个", { n: r.sellerIds.length }));
  if (r.percentage != null) parts.push(tr("按比例 {{p}}%", { p: r.percentage }));
  if (!parts.length) return <Tag>{tr("全量")}</Tag>;
  return (
    <Space size={4} wrap title={raw}>
      {parts.map((s) => (
        <Tag key={s} color="blue">
          {s}
        </Tag>
      ))}
    </Space>
  );
}

export const flagRuleRules: Rule[] = [
  {
    validator: (_, raw?: string) => {
      if (!raw || !raw.trim()) return Promise.resolve();
      const p = parseRuleJson(raw);
      if (!p.ok || !isPlainObject(p.value)) return Promise.reject(new Error(tr("JSON 格式不正确，请检查括号、引号与逗号")));
      const r = p.value as Record<string, unknown>;
      const ids = (x: unknown) => x === undefined || (Array.isArray(x) && x.every((n) => typeof n === "string" && /^[1-9]\d*$/.test(n)));
      if (!ids(r.userIds) || !ids(r.sellerIds)) return Promise.reject(new Error(tr("用户 / 商家 ID 须为正整数")));
      if (r.percentage !== undefined && !(Number.isInteger(r.percentage) && (r.percentage as number) >= 0 && (r.percentage as number) <= 100))
        return Promise.reject(new Error(tr("比例须为 0–100 的整数")));
      if (r.envs !== undefined && !(Array.isArray(r.envs) && r.envs.every((e) => typeof e === "string"))) return Promise.reject(new Error(tr("环境须为文本列表")));
      return Promise.resolve();
    },
  },
];

/**
 * 灰度规则（feature_flag.rules，字段见后端 FlagRule）：环境、用户与商家白名单、按比例。
 * 留空 = 打开后全量；只填环境 = 这些环境内全量；填了白名单或比例 = 命中任一条才开。含表单不支持的字段时只能用 JSON 编辑。
 */
export function FlagRulesEditor({ id, value, onChange }: { id?: string; value?: string; onChange?: (v: string) => void }) {
  const initial = parseRule(value);
  const [advanced, setAdvanced] = useState(initial === null);
  const set = (v: string) => onChange?.(v);
  const r = parseRule(value);
  const rule: FlagRule = r ?? {};
  const emit = (next: FlagRule) => set(serializeRule(next));
  const toIds = (xs: string[]) => Array.from(new Set(xs.map((x) => x.trim()).filter((x) => /^[1-9]\d*$/.test(x))));
  const canForm = r !== null;
  return (
    <Space direction="vertical" size={12} style={{ width: "100%" }}>
      {advanced ? (
        <Input.TextArea id={id} rows={4} value={value} onChange={(e) => set(e.target.value)} style={{ fontFamily: "monospace" }} placeholder={tr("留空 = 打开后全量生效")} />
      ) : (
        <>
          <Space direction="vertical" size={4} style={{ width: "100%" }}>
            <span>{tr("生效环境（不选 = 所有环境）")}</span>
            <Select id={id} aria-label={tr("生效环境")} mode="tags" style={{ width: "100%" }} options={ENV_OPTIONS} value={rule.envs ?? []} onChange={(envs: string[]) => emit({ ...rule, envs })} />
          </Space>
          <Space direction="vertical" size={4} style={{ width: "100%" }}>
            <span>{tr("指定用户 ID（命中即开）")}</span>
            <Select aria-label={tr("指定用户 ID")} mode="tags" open={false} tokenSeparators={[",", "，", " "]} style={{ width: "100%" }} value={rule.userIds ?? []} onChange={(xs: string[]) => emit({ ...rule, userIds: toIds(xs) })} />
          </Space>
          <Space direction="vertical" size={4} style={{ width: "100%" }}>
            <span>{tr("指定商家 ID（命中即开；一期自营商家为 1）")}</span>
            <Select aria-label={tr("指定商家 ID")} mode="tags" open={false} tokenSeparators={[",", "，", " "]} style={{ width: "100%" }} value={rule.sellerIds ?? []} onChange={(xs: string[]) => emit({ ...rule, sellerIds: toIds(xs) })} />
          </Space>
          <Space direction="vertical" size={4}>
            <span>{tr("按比例放量（按用户稳定分桶，不填 = 不按比例）")}</span>
            <InputNumber aria-label={tr("放量比例")} min={0} max={100} precision={0} suffix="%" style={{ width: 160 }} value={rule.percentage ?? null} onChange={(p) => emit({ ...rule, percentage: p ?? undefined })} />
          </Space>
        </>
      )}
      <Space size={8}>
        <Switch size="small" checked={advanced} aria-label={tr("高级：编辑 JSON")} disabled={advanced && !canForm} onChange={setAdvanced} />
        <Typography.Text type="secondary">{tr("高级：编辑 JSON")}</Typography.Text>
      </Space>
      {advanced && !canForm && <Alert type="warning" showIcon message={tr("当前内容含表单不支持的字段或格式不正确，只能用 JSON 编辑。")} />}
    </Space>
  );
}
