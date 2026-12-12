import { useQuery } from "@tanstack/react-query";
import {
  Drawer,
  Input,
  InputNumber,
  Select,
  Space,
  Table,
  Typography,
} from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { toLocalInput } from "./HomeConfigPage";
import { adminApi, type SearchOpsTermRule } from "../../api";
import { t } from "../../i18n";
import {
  ACTIONS,
  ACTION_LABEL,
  BOOST_FIELDS,
  statusTag,
  nextStatus,
  windowIso,
  parseIds,
  useSave,
} from "./searchOpsShared";

/** 搜索运营“词规则”页签（从 SearchOpsPage 拆出）。 */
export interface RuleForm {
  query: string;
  action: string;
  productIds?: string;
  url?: string;
  field?: string;
  value?: string;
  factor?: number;
  startAt?: string;
  endAt?: string;
}

/** 表单值 → 接口请求：只带当前动作用到的字段。 */
export function toRuleRequest(v: RuleForm) {
  const base = { query: v.query, action: v.action as SearchOpsTermRule["action"], startAt: windowIso(v.startAt), endAt: windowIso(v.endAt) };
  switch (v.action) {
    case "PIN":
    case "BLOCK":
      return { ...base, productIds: parseIds(v.productIds) };
    case "REDIRECT":
      return { ...base, url: v.url };
    default:
      return { ...base, field: v.field, value: v.value, factor: v.factor };
  }
}

export function ruleDetail(r: SearchOpsTermRule) {
  switch (r.action) {
    case "PIN":
      return t("产品 {{value}}", { value: (r.productIds ?? []).join(", ") });
    case "BLOCK":
      return r.productIds?.length ? t("隐藏产品所在款 {{value}}", { value: r.productIds.join(", ") }) : t("屏蔽整个词（零结果）");
    case "REDIRECT":
      return r.url;
    default:
      return `${r.field} = ${r.value} × ${r.factor}`;
  }
}

export function RulesTab() {
  const save = useSave("search-ops-rules");
  const { data, isLoading } = useQuery({ queryKey: ["search-ops-rules"], queryFn: () => adminApi.searchOpsListTermRules() });
  const [editing, setEditing] = useState<SearchOpsTermRule | "new" | null>(null);
  const [form] = Form.useForm<RuleForm>();
  const action = Form.useWatch("action", form);
  const open = (r: SearchOpsTermRule | "new") => {
    setEditing(r);
    form.setFieldsValue(
      r === "new"
        ? { query: "", action: "PIN", productIds: "", url: "", field: "brand_id", value: "", factor: undefined, startAt: "", endAt: "" }
        : { query: r.query, action: r.action, productIds: (r.productIds ?? []).join(", "), url: r.url ?? "", field: r.field ?? "brand_id", value: r.value ?? "", factor: r.factor, startAt: toLocalInput(r.startAt) ?? "", endAt: toLocalInput(r.endAt) ?? "" },
    );
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{t("按查询词精确匹配（忽略大小写与多余空格），保存后最迟 1 分钟生效。置顶、提权、降权只在综合排序生效；跳转只允许站内路径。")}</Typography.Text>
      <Button type="primary" onClick={() => open("new")}>
        {t("新建干预")}</Button>
      <Table
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        loading={isLoading}
        dataSource={data ?? []}
        pagination={false}
        columns={[
          { title: t("查询词"), dataIndex: "query" },
          { title: t("动作"), dataIndex: "action", width: 90, render: (a: string) => ACTION_LABEL[a] ?? a },
          { title: t("内容"), render: (_, r) => ruleDetail(r) },
          { title: t("状态"), dataIndex: "status", width: 100, render: statusTag },
          {
            title: t("操作"),
            width: 150,
            render: (_, r) => (
              <Space>
                <Button type="link" size="small" onClick={() => open(r)}>
                  {t("编辑")}</Button>
                <Button
                  type="link"
                  size="small"
                  onClick={() =>
                    void save(() =>
                      adminApi.searchOpsUpdateTermRule(r.id as string, {
                        query: r.query,
                        action: r.action,
                        productIds: r.productIds,
                        url: r.url,
                        field: r.field,
                        value: r.value,
                        factor: r.factor,
                        startAt: r.startAt,
                        endAt: r.endAt,
                        status: nextStatus(r.status),
                        version: r.version,
                      }),
                    )
                  }
                >
                  {r.status === "ACTIVE" ? t("下线") : t("启用")}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Drawer title={editing === "new" ? t("新建搜索词干预") : t("编辑搜索词干预")} open={editing !== null} onClose={() => setEditing(null)} destroyOnClose forceRender>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            const row = editing;
            const ok = await save(() =>
              row === "new" || row === null
                ? adminApi.searchOpsCreateTermRule({ ...toRuleRequest(v), status: "ACTIVE" })
                : adminApi.searchOpsUpdateTermRule(row.id as string, { ...toRuleRequest(v), status: row.status, version: row.version }),
            );
            if (ok) setEditing(null);
          }}
        >
          <Form.Item name="query" label={t("查询词")} rules={[{ required: true, message: t("请填写查询词") }]}>
            <Input />
          </Form.Item>
          <Form.Item name="action" label={t("动作")} rules={[{ required: true }]}>
            <Select options={ACTIONS} aria-label={t("动作")} />
          </Form.Item>
          {(action === "PIN" || action === "BLOCK") && (
            <Form.Item
              name="productIds"
              label={t("产品 ID（逗号分隔，最多 20 个）")}
              rules={action === "PIN" ? [{ required: true, message: t("请填写产品 ID") }] : []}
              extra={action === "BLOCK" ? t("留空表示屏蔽整个词：零结果，不进联想和热搜。填写时对该词隐藏这些产品所在的款。") : t("按填写顺序排在最前面。")}
            >
              <Input />
            </Form.Item>
          )}
          {action === "REDIRECT" && (
            <Form.Item name="url" label={t("跳转地址（站内路径）")} rules={[{ required: true, message: t("请填写站内路径，如 /c/mugs-12") }]}>
              <Input placeholder="/c/mugs-12" />
            </Form.Item>
          )}
          {(action === "BOOST" || action === "BURY") && (
            <>
              <Form.Item name="field" label={t("字段")} rules={[{ required: true }]}>
                <Select options={BOOST_FIELDS} aria-label={t("字段")} />
              </Form.Item>
              <Form.Item name="value" label={t("字段值")} rules={[{ required: true, message: t("请填写字段值") }]}>
                <Input />
              </Form.Item>
              <Form.Item name="factor" label={action === "BOOST" ? t("系数（大于 1，最大 10）") : t("系数（0 到 1 之间）")} rules={[{ required: true, message: t("请填写系数") }]}>
                <InputNumber min={0.01} max={10} step={0.1} style={{ width: "100%" }} />
              </Form.Item>
            </>
          )}
          <Form.Item name="startAt" label={t("开始时间（可选）")}>
            <Input type="datetime-local" />
          </Form.Item>
          <Form.Item name="endAt" label={t("结束时间（可选）")}>
            <Input type="datetime-local" />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存")}</Button>
        </Form>
      </Drawer>
    </Space>
  );
}
