import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useMemo, useState } from "react";
import { ConfigValueEditor, FlagRulesEditor, TYPE_LABEL, configValueRules, describeRules, flagRuleRules } from "./ConfigValueEditor";
import { configApi, type ConfigItem, type FlagItem } from "./configApi";
import { t as tr } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

/** 键名第一段（agent、payment…）作为模块，用于筛选。 */
const moduleOf = (key?: string) => (key ?? "").split(".")[0];

/** 列表在一屏内滚动：顶栏、页头、说明、筛选、页签与分页约占 400px。 */
const TABLE_SCROLL = { x: 1100, y: "calc(100vh - 465px)" } as const;
const PAGINATION = { defaultPageSize: 20, showSizeChanger: true, showTotal: (n: number) => tr("共 {{n}} 项", { n }) };

function matches(q: string, ...fields: (string | undefined)[]) {
  const k = q.trim().toLowerCase();
  return !k || fields.some((f) => f?.toLowerCase().includes(k));
}

/**
 * 系统设置 / 参数与功能开关（管理后台 #16，权限 system:config；一期收尾切片 F，变更 iteration-4 #396，检查表 D1）。
 * 只能修改已登记的参数与开关；每次修改二次确认（旧值 → 新值）并记审计；本实例立即生效，其他实例 30 秒内。
 */
export function ConfigPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [q, setQ] = useState("");
  const [mod, setMod] = useState<string>();
  const [editing, setEditing] = useState<ConfigItem>();
  const [editingRules, setEditingRules] = useState<FlagItem>();
  const configs = useQuery({ queryKey: ["system-configs"], queryFn: configApi.configs });
  const flags = useQuery({ queryKey: ["system-flags"], queryFn: configApi.flags });
  const modules = useMemo(
    () => Array.from(new Set([...(flags.data ?? []), ...(configs.data ?? [])].map((x) => moduleOf(x.key)))).sort().map((m) => ({ value: m, label: m })),
    [flags.data, configs.data],
  );
  const keep = (key?: string, description?: string) => (!mod || moduleOf(key) === mod) && matches(q, key, description);
  const refresh = () => {
    qc.invalidateQueries({ queryKey: ["system-configs"] });
    qc.invalidateQueries({ queryKey: ["system-flags"] });
  };
  const fail = (e: unknown) => {
    message.error(errorMessage(e, tr("修改失败")));
    refresh();
  };

  const confirmConfig = (c: ConfigItem, value: string, reason?: string) =>
    modal.confirm({
      title: tr("修改参数 {{key}}？", { key: c.key }),
      content: (
        <div>
          <div>{tr("旧值：")}<code>{c.value || tr("（空）")}</code></div>
          <div>{tr("新值：")}<code>{value || tr("（空）")}</code></div>
          <Typography.Text type="secondary">{tr("修改记审计；本实例立即生效，其他实例 30 秒内生效。")}</Typography.Text>
        </div>
      ),
      onOk: async () => {
        try {
          await configApi.updateConfig(c.key!, value, c.version!, reason);
          message.success(tr("已修改"));
          setEditing(undefined);
          refresh();
        } catch (e) {
          fail(e);
        }
      },
    });

  const confirmFlag = (f: FlagItem, enabled: boolean, rules: string | undefined, reason?: string) =>
    modal.confirm({
      title: tr("{{value}}功能开关 {{key}}？", { value: enabled === f.enabled ? tr("修改规则") : enabled ? tr("打开") : tr("关闭"), key: f.key }),
      content: (
        <div>
          <div>{f.description}</div>
          <div>{tr("状态：")}{f.enabled ? tr("开") : tr("关")} → {enabled ? tr("开") : tr("关")}</div>
          {rules !== f.rules && (
            <div>{tr("规则：")}<code>{f.rules || tr("（全量）")}</code> → <code>{rules || tr("（全量）")}</code></div>
          )}
          <Typography.Text type="secondary">{tr("修改记审计；30 秒内全部实例生效。")}</Typography.Text>
        </div>
      ),
      onOk: async () => {
        try {
          await configApi.updateFlag(f.key!, enabled, rules, f.version!, reason);
          message.success(tr("已修改"));
          setEditingRules(undefined);
          refresh();
        } catch (e) {
          fail(e);
        }
      },
    });

  return (
    <Card title={tr("参数与功能开关")}>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message={tr("只能修改已登记的参数与开关。修改需二次确认并记审计；本实例立即生效，其他实例（另一 web 副本与 worker）30 秒内生效。")}
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <Select allowClear aria-label={tr("按模块筛选")} placeholder={tr("全部模块")} style={{ width: 200 }} options={modules} value={mod} onChange={setMod} showSearch />
        <Input.Search allowClear placeholder={tr("按键名或说明搜索")} style={{ width: 320 }} onChange={(e) => setQ(e.target.value)} />
      </Space>
      <Tabs
        items={[
          {
            key: "flags",
            label: tr("功能开关"),
            children: (
              <Table<FlagItem>
                rowKey="key"
                size="middle"
                sticky={{ offsetHeader: 56 }}
                scroll={TABLE_SCROLL}
                loading={flags.isPending}
                dataSource={flags.data?.filter((f) => keep(f.key, f.description))}
                pagination={PAGINATION}
                columns={[
                  { title: tr("开关"), dataIndex: "key", width: 260, render: (k: string) => <code>{k}</code> },
                  { title: tr("说明"), dataIndex: "description" },
                  { title: tr("灰度规则"), dataIndex: "rules", width: 200, render: (r?: string) => describeRules(r) },
                  { title: tr("更新时间"), dataIndex: "updatedAt", width: 170, render: time },
                  {
                    title: tr("状态"),
                    dataIndex: "enabled",
                    width: 80,
                    render: (on: boolean, f) => (
                      <Switch
                        checked={on}
                        checkedChildren={tr("开")}
                        unCheckedChildren={tr("关")}
                        aria-label={tr("切换 {{key}}", { key: f.key })}
                        onChange={(next) => confirmFlag(f, next, f.rules)}
                      />
                    ),
                  },
                  {
                    title: tr("操作"),
                    width: 100,
                    fixed: "right",
                    render: (_, f) => (
                      <Button type="link" size="small" onClick={() => setEditingRules(f)}>
                        {tr("改规则")}</Button>
                    ),
                  },
                ]}
              />
            ),
          },
          {
            key: "configs",
            label: tr("运行参数"),
            children: (
              <Table<ConfigItem>
                rowKey="key"
                size="middle"
                sticky={{ offsetHeader: 56 }}
                scroll={TABLE_SCROLL}
                loading={configs.isPending}
                dataSource={configs.data?.filter((c) => keep(c.key, c.description))}
                pagination={PAGINATION}
                columns={[
                  { title: tr("参数"), dataIndex: "key", width: 260, render: (k: string) => <code>{k}</code> },
                  { title: tr("说明"), dataIndex: "description" },
                  { title: tr("类型"), dataIndex: "valueType", width: 90, render: (t: string) => <Tag>{TYPE_LABEL[t] ?? t}</Tag> },
                  {
                    title: tr("当前值"),
                    dataIndex: "value",
                    width: 240,
                    render: (v: string, c) =>
                      c.sensitive ? (
                        <Tag color="orange">{tr("已掩码")}{" "}{v}</Tag>
                      ) : (
                        <Typography.Text code ellipsis={{ tooltip: v }} style={{ maxWidth: 220 }}>
                          {v || tr("（空）")}
                        </Typography.Text>
                      ),
                  },
                  { title: tr("更新时间"), dataIndex: "updatedAt", width: 170, render: time },
                  {
                    title: tr("操作"),
                    width: 80,
                    fixed: "right",
                    render: (_, c) => (
                      <Button type="link" size="small" disabled={c.sensitive} onClick={() => setEditing(c)}>
                        {tr("修改")}</Button>
                    ),
                  },
                ]}
              />
            ),
          },
        ]}
      />

      <Modal title={tr("修改参数 {{value}}", { value: editing?.key ?? "" })} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden width={editing?.valueType === "JSON" ? 720 : 520}>
        {editing && (
          <Form
            layout="vertical"
            initialValues={{ value: editing.value }}
            onFinish={(v: { value?: string; reason?: string }) => confirmConfig(editing, v.value ?? "", v.reason)}
          >
            <Typography.Paragraph type="secondary">{editing.description}</Typography.Paragraph>
            <Form.Item
              name="value"
              label={tr("值（{{value}}）", { value: TYPE_LABEL[editing.valueType ?? ""] ?? editing.valueType })}
              rules={configValueRules(editing.valueType, editing.key, editing.value)}
            >
              <ConfigValueEditor valueType={editing.valueType} configKey={editing.key} original={editing.value} />
            </Form.Item>
            <Form.Item name="reason" label={tr("修改原因（进审计，可选）")}>
              <Input maxLength={200} />
            </Form.Item>
            <Button type="primary" htmlType="submit">
              {tr("保存")}</Button>
          </Form>
        )}
      </Modal>

      <Modal title={tr("灰度规则 {{value}}", { value: editingRules?.key ?? "" })} open={!!editingRules} onCancel={() => setEditingRules(undefined)} footer={null} destroyOnHidden width={600}>
        {editingRules && (
          <Form
            layout="vertical"
            initialValues={{ rules: editingRules.rules ?? "" }}
            onFinish={(v: { rules?: string; reason?: string }) =>
              confirmFlag(editingRules, editingRules.enabled ?? false, v.rules?.trim() ? v.rules.trim() : undefined, v.reason)
            }
          >
            <Typography.Paragraph type="secondary">
              {tr("都不填 = 打开后全量生效；只选环境 = 这些环境内全量；填了用户、商家或比例 = 命中任一条才生效。")}
            </Typography.Paragraph>
            <Form.Item name="rules" label={tr("规则")} rules={flagRuleRules}>
              <FlagRulesEditor />
            </Form.Item>
            <Form.Item name="reason" label={tr("修改原因（进审计，可选）")}>
              <Input maxLength={200} />
            </Form.Item>
            <Button type="primary" htmlType="submit">
              {tr("保存")}</Button>
          </Form>
        )}
      </Modal>
    </Card>
  );
}
