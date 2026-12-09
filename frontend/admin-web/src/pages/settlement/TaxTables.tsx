import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { App, DatePicker, Input, Select, Space, Table, Typography } from "antd";
import { Button } from "../../ui/async";
import dayjs from "dayjs";
import { useState } from "react";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
type TaxSettingItem = S["TaxSettingItem"];
type TaxCodeMapping = S["TaxCodeMapping"];

/**
 * 税务参数的表格化编辑（管理后台 #9，变更 iteration-5 #537、#539）：仍存 sys_config 的 JSON，表格只是编辑方式；保存时服务端按结构校验，记审计。
 * 行内值都按字符串保存（金额与税率不用浮点）。
 */
type Row = Record<string, string> & { key: string };

let seq = 0;
const key = () => `r${++seq}`;

/** 美国 50 州 + DC 的两字母代码（税务表格的“州”列用下拉，避免手写错）。 */
export const US_STATES = [
  "AL", "AK", "AZ", "AR", "CA", "CO", "CT", "DE", "DC", "FL", "GA", "HI", "ID", "IL", "IN", "IA", "KS", "KY", "LA", "ME", "MD", "MA", "MI", "MN", "MS", "MO",
  "MT", "NE", "NV", "NH", "NJ", "NM", "NY", "NC", "ND", "OH", "OK", "OR", "PA", "RI", "SC", "SD", "TN", "TX", "UT", "VT", "VA", "WA", "WV", "WI", "WY",
];
const STATE_OPTIONS = US_STATES.map((s) => ({ value: s, label: s }));
const DAY = "YYYY-MM-DD";

/** options：固定选项（optionLabels 给中文名）；kind=state 州下拉，kind=date 日期选择（存 yyyy-MM-dd）。 */
export type Column = {
  field: string;
  title: string;
  width?: number;
  options?: string[];
  optionLabels?: Record<string, string>;
  placeholder?: string;
  kind?: "state" | "date";
};

export function JsonTableEditor({
  item,
  columns,
  parse,
  serialize,
  hint,
  onSave,
}: {
  item?: TaxSettingItem;
  columns: Column[];
  parse: (raw: string) => Record<string, string>[];
  serialize: (rows: Record<string, string>[]) => string;
  hint: string;
  onSave: (item: TaxSettingItem, value: string) => void;
}) {
  const [rows, setRows] = useState<Row[]>();
  if (!item) return null;
  let base: Row[] = [];
  let broken = false;
  try {
    base = parse(item.value ?? "").map((r) => ({ ...r, key: key() }));
  } catch {
    broken = true;
  }
  const data = rows ?? base;
  const set = (k: string, field: string, value: string) => setRows(data.map((r) => (r.key === k ? { ...r, [field]: value } : r)));
  const empty = Object.fromEntries(columns.map((c) => [c.field, ""])) as Record<string, string>;
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{hint}</Typography.Text>
      {broken && <Typography.Text type="danger">{t("当前值不是表格能识别的结构，请在下方“高级：编辑 JSON”里修改。")}</Typography.Text>}
      <Table<Row>
        rowKey="key"
        size="small"
        pagination={false}
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 444px)" }}
        dataSource={data}
        columns={[
          ...columns.map((c) => ({
            title: c.title,
            dataIndex: c.field,
            width: c.width,
            render: (v: string, r: Row) =>
              c.kind === "state" ? (
                <Select
                  aria-label={`${c.title} ${r.key}`}
                  showSearch
                  value={v || undefined}
                  placeholder={c.placeholder}
                  style={{ width: c.width ?? 90 }}
                  options={v && !US_STATES.includes(v) ? [...STATE_OPTIONS, { value: v, label: v }] : STATE_OPTIONS}
                  onChange={(x) => set(r.key, c.field, x)}
                />
              ) : c.kind === "date" ? (
                <DatePicker
                  aria-label={`${c.title} ${r.key}`}
                  value={v && dayjs(v, DAY, true).isValid() ? dayjs(v, DAY) : null}
                  format={DAY}
                  style={{ width: c.width ?? 140 }}
                  onChange={(d) => set(r.key, c.field, d ? d.format(DAY) : "")}
                />
              ) : c.options ? (
                <Select
                  aria-label={`${c.title} ${r.key}`}
                  value={v || c.options[0]}
                  style={{ width: c.width ?? 120 }}
                  options={c.options.map((o) => ({ value: o, label: c.optionLabels?.[o] ?? o }))}
                  onChange={(x) => set(r.key, c.field, x)}
                />
              ) : (
                <Input aria-label={`${c.title} ${r.key}`} value={v} placeholder={c.placeholder} onChange={(e) => set(r.key, c.field, e.target.value)} />
              ),
          })),
          {
            title: t("操作"),
            width: 80,
            render: (_: unknown, r: Row) => (
              <Button size="small" type="link" danger onClick={() => setRows(data.filter((x) => x.key !== r.key))}>
                {t("删除")}</Button>
            ),
          },
        ]}
      />
      <Space>
        <Button onClick={() => setRows([...data, { ...empty, key: key() }])}>{t("添加一行")}</Button>
        {rows !== undefined && <Button onClick={() => setRows(undefined)}>{t("放弃修改")}</Button>}
        <Button
          type="primary"
          disabled={rows === undefined}
          onClick={() => {
            onSave(item, serialize(data.map((r) => Object.fromEntries(Object.entries(r).filter(([k]) => k !== "key")))));
            setRows(undefined);
          }}
        >
          {t("保存")}</Button>
      </Space>
    </Space>
  );
}

/** {"CA":"7.25"} ↔ [{state, rate}] */
export const stateRates = {
  parse: (raw: string) => Object.entries(JSON.parse(raw || "{}") as Record<string, string>).map(([state, rate]) => ({ state, rate: String(rate) })),
  serialize: (rows: Record<string, string>[]) =>
    JSON.stringify(Object.fromEntries(rows.filter((r) => r.state).map((r) => [r.state.trim().toUpperCase(), r.rate.trim()]))),
};

/** {"CA":{"900":"9.50"}} ↔ [{state, prefix, rate}] */
export const zipRates = {
  parse: (raw: string) =>
    Object.entries(JSON.parse(raw || "{}") as Record<string, Record<string, string>>).flatMap(([state, m]) =>
      Object.entries(m).map(([prefix, rate]) => ({ state, prefix, rate: String(rate) })),
    ),
  serialize: (rows: Record<string, string>[]) => {
    const out: Record<string, Record<string, string>> = {};
    for (const r of rows.filter((x) => x.state && x.prefix)) {
      const s = r.state.trim().toUpperCase();
      (out[s] ??= {})[r.prefix.trim()] = r.rate.trim();
    }
    return JSON.stringify(out);
  },
};

const FEE_FIELDS = ["code", "state", "amount", "scope", "minTaxableAmount", "effectiveFrom", "effectiveTo"];

/** [{code, state, amount, scope, minTaxableAmount, effectiveFrom, effectiveTo}]：空字段不写 */
export const feeRules = {
  parse: (raw: string) =>
    (JSON.parse(raw || "[]") as Record<string, unknown>[]).map((r) => Object.fromEntries(FEE_FIELDS.map((f) => [f, r[f] == null ? "" : String(r[f])]))),
  serialize: (rows: Record<string, string>[]) =>
    JSON.stringify(
      rows
        .filter((r) => r.code)
        .map((r) => Object.fromEntries(FEE_FIELDS.filter((f) => r[f]?.trim()).map((f) => [f, f === "state" ? r[f].trim().toUpperCase() : r[f].trim()]))),
    ),
};


/** [{state, effectiveDate}] ↔ 同结构行（已登记征税的州）。 */
export const registeredStates = {
  parse: (raw: string) =>
    (JSON.parse(raw || "[]") as Record<string, unknown>[]).map((r) => ({ state: String(r.state ?? ""), effectiveDate: String(r.effectiveDate ?? "") })),
  serialize: (rows: Record<string, string>[]) =>
    JSON.stringify(rows.filter((r) => r.state).map((r) => ({ state: r.state.trim().toUpperCase(), effectiveDate: (r.effectiveDate ?? "").trim() }))),
};

/** 经济关联阈值 {defaultSales, defaultOrders, nearRatio, states:{XX:{sales, orders}}} 的按州覆盖 ↔ [{state, sales, orders}]。 */
export type Thresholds = { defaultSales?: string; defaultOrders?: number | null; nearRatio?: string; states?: Record<string, { sales?: string; orders?: number }> };
export const thresholdStates = {
  parse: (raw: string) =>
    Object.entries((JSON.parse(raw || "{}") as Thresholds).states ?? {}).map(([state, v]) => ({
      state,
      sales: v?.sales == null ? "" : String(v.sales),
      orders: v?.orders == null ? "" : String(v.orders),
    })),
  toStates: (rows: Record<string, string>[]) =>
    Object.fromEntries(
      rows
        .filter((r) => r.state)
        .map((r) => {
          const v: { sales?: string; orders?: number } = {};
          if (r.sales?.trim()) v.sales = r.sales.trim();
          if (r.orders?.trim()) v.orders = Number(r.orders.trim());
          return [r.state.trim().toUpperCase(), v];
        }),
    ),
};

/** 逗号分隔的州 ↔ 州代码数组（运费随商品计税的州，存的是 STRING 不是 JSON）。 */
export const stateList = {
  parse: (raw: string) =>
    (raw ?? "")
      .split(",")
      .map((s) => s.trim().toUpperCase())
      .filter(Boolean),
  serialize: (states: string[]) => [...new Set(states.map((s) => s.trim().toUpperCase()).filter(Boolean))].join(","),
};

/** 小数税率（0.13）↔ 百分数（13），按字符串换算避免浮点误差；非数字原样返回，交给后端校验。 */
function shiftDecimal(v: string, places: number): string {
  const t = v.trim();
  if (!/^\d+(\.\d+)?$/.test(t)) return t;
  const [int, frac = ""] = t.split(".");
  const digits = int + frac;
  const point = int.length + places;
  const padded = point <= 0 ? "0".repeat(1 - point) + digits : digits.padEnd(point, "0");
  const at = point <= 0 ? 1 : point;
  const whole = padded.slice(0, at).replace(/^0+(?=\d)/, "");
  const rest = padded.slice(at).replace(/0+$/, "");
  return rest ? `${whole}.${rest}` : whole;
}

/** 价内含税税率表（中国站，cn-#37）：{@code 编码=0.13,SHIPPING=0.09} ↔ [{code, rate(百分数)}]；运费键 SHIPPING。 */
export const inclusiveRates = {
  parse: (raw: string) =>
    (raw ?? "")
      .split(",")
      .map((p) => p.trim())
      .filter(Boolean)
      .map((p) => {
        const i = p.indexOf("=");
        if (i <= 0) throw new Error("bad entry");
        return { code: p.slice(0, i).trim(), rate: shiftDecimal(p.slice(i + 1), 2) };
      }),
  serialize: (rows: Record<string, string>[]) =>
    rows
      .filter((r) => r.code?.trim())
      .map((r) => `${r.code.trim().toUpperCase()}=${shiftDecimal(r.rate ?? "", -2)}`)
      .join(","),
};

const base = "/api/admin/v1/tax";

/** 商品税码映射（变更 iteration-5 #539）：按后台类目维护默认税码；商品没有单独设置时用类目的。 */
export function TaxCodeMappings() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["tax-code-mappings"], queryFn: () => request<TaxCodeMapping[]>(`${base}/code-mappings`) });
  const [edits, setEdits] = useState<Record<string, string>>({});
  const [filter, setFilter] = useState("");
  const save = async (r: TaxCodeMapping) => {
    try {
      await request<TaxCodeMapping>(`${base}/code-mappings/${r.categoryId}`, { method: "PUT", body: { taxCode: edits[r.categoryId!] ?? "" } });
      message.success(t("已保存"));
      setEdits((all) => Object.fromEntries(Object.entries(all).filter(([k]) => k !== r.categoryId)));
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
    qc.invalidateQueries({ queryKey: ["tax-code-mappings"] });
  };
  const rows = (q.data ?? []).filter((r) => !filter || r.path?.toLowerCase().includes(filter.toLowerCase()));
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">
        {t("Stripe 税码格式 txcd_ + 8 位数字（如 txcd_99999999 一般有形商品、txcd_00000000 免税）。留空 = 继承上级 / Stripe 默认。修改记审计。")}</Typography.Text>
      <Input.Search placeholder={t("按类目路径筛选")} allowClear aria-label={t("按类目路径筛选")} style={{ width: 320 }} onSearch={setFilter} />
      <Table<TaxCodeMapping>
        rowKey="categoryId"
        size="small"
        loading={q.isPending}
        dataSource={rows}
        pagination={{ pageSize: 50 }}
        columns={[
          { title: t("类目"), dataIndex: "path" },
          { title: t("末级"), dataIndex: "leaf", render: (v: boolean) => (v ? t("是") : "") },
          {
            title: t("税码"),
            render: (_, r) => (
              <Input
                aria-label={t("税码 {{path}}", { path: r.path })}
                style={{ width: 180 }}
                value={edits[r.categoryId!] ?? r.taxCode ?? ""}
                onChange={(e) => setEdits({ ...edits, [r.categoryId!]: e.target.value })}
              />
            ),
          },
          {
            title: "",
            render: (_, r) => (
              <Button size="small" disabled={edits[r.categoryId!] === undefined} onClick={() => save(r)}>
                {t("保存")}</Button>
            ),
          },
        ]}
      />
    </Space>
  );
}
