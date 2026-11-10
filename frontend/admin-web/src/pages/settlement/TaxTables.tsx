import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { App, Button, Input, Select, Space, Table, Typography } from "antd";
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

export type Column = { field: string; title: string; width?: number; options?: string[]; placeholder?: string };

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
      {broken && <Typography.Text type="danger">{t("当前值不是表格能识别的结构，请用“JSON 原文”修改。")}</Typography.Text>}
      <Table<Row>
        rowKey="key"
        size="small"
        pagination={false}
        dataSource={data}
        columns={[
          ...columns.map((c) => ({
            title: c.title,
            dataIndex: c.field,
            width: c.width,
            render: (v: string, r: Row) =>
              c.options ? (
                <Select
                  aria-label={`${c.title} ${r.key}`}
                  value={v || c.options[0]}
                  style={{ width: c.width ?? 120 }}
                  options={c.options.map((o) => ({ value: o, label: o }))}
                  onChange={(x) => set(r.key, c.field, x)}
                />
              ) : (
                <Input aria-label={`${c.title} ${r.key}`} value={v} placeholder={c.placeholder} onChange={(e) => set(r.key, c.field, e.target.value)} />
              ),
          })),
          {
            title: "",
            width: 60,
            render: (_: unknown, r: Row) => (
              <Button size="small" type="link" danger onClick={() => setRows(data.filter((x) => x.key !== r.key))}>
                {t("删除")}</Button>
            ),
          },
        ]}
      />
      <Space>
        <Button onClick={() => setRows([...data, { ...empty, key: key() }])}>{t("添加一行")}</Button>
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
