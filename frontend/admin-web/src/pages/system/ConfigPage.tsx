import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Select, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { configApi, type ConfigItem, type FlagItem } from "./configApi";
import { t as tr } from "../../i18n";

const time = (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "-");

const TYPE_HINT: Record<string, string> = {
  INT: tr("整数"),
  LONG: tr("整数"),
  BOOL: "true / false",
  DURATION: tr("ISO-8601 时长，如 P7D（7 天）、PT30M（30 分钟）"),
  JSON: "JSON",
  STRING: tr("文本"),
  DECIMAL: tr("非负数字，如 10.00（不带货币符号）"),
};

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
  const [editing, setEditing] = useState<ConfigItem>();
  const [editingRules, setEditingRules] = useState<FlagItem>();
  const configs = useQuery({ queryKey: ["system-configs"], queryFn: configApi.configs });
  const flags = useQuery({ queryKey: ["system-flags"], queryFn: configApi.flags });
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
      <Input.Search allowClear placeholder={tr("按键名或说明搜索")} style={{ maxWidth: 360, marginBottom: 12 }} onChange={(e) => setQ(e.target.value)} />
      <Tabs
        items={[
          {
            key: "flags",
            label: tr("功能开关"),
            children: (
              <Table<FlagItem>
                rowKey="key"
                loading={flags.isPending}
                dataSource={flags.data?.filter((f) => matches(q, f.key, f.description))}
                pagination={false}
                columns={[
                  { title: tr("开关"), dataIndex: "key", render: (k: string) => <code>{k}</code> },
                  { title: tr("说明"), dataIndex: "description" },
                  { title: tr("灰度规则"), dataIndex: "rules", render: (r?: string) => (r ? <code>{r}</code> : <Tag>{tr("全量")}</Tag>) },
                  { title: tr("更新时间"), dataIndex: "updatedAt", render: time },
                  {
                    title: tr("状态"),
                    dataIndex: "enabled",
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
                    render: (_, f) => (
                      <Button size="small" onClick={() => setEditingRules(f)}>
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
                loading={configs.isPending}
                dataSource={configs.data?.filter((c) => matches(q, c.key, c.description))}
                pagination={false}
                columns={[
                  { title: tr("参数"), dataIndex: "key", render: (k: string) => <code>{k}</code> },
                  { title: tr("说明"), dataIndex: "description" },
                  { title: tr("类型"), dataIndex: "valueType", render: (t: string) => <Tag>{t}</Tag> },
                  {
                    title: tr("当前值"),
                    dataIndex: "value",
                    render: (v: string, c) => (c.sensitive ? <Tag color="orange">{tr("已掩码")}{" "}{v}</Tag> : <code style={{ wordBreak: "break-all" }}>{v || tr("（空）")}</code>),
                  },
                  { title: tr("更新时间"), dataIndex: "updatedAt", render: time },
                  {
                    title: tr("操作"),
                    render: (_, c) => (
                      <Button size="small" disabled={c.sensitive} onClick={() => setEditing(c)}>
                        {tr("修改")}</Button>
                    ),
                  },
                ]}
              />
            ),
          },
        ]}
      />

      <Modal title={tr("修改参数 {{value}}", { value: editing?.key ?? "" })} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        {editing && (
          <Form
            layout="vertical"
            initialValues={{ value: editing.value }}
            onFinish={(v: { value?: string; reason?: string }) => confirmConfig(editing, v.value ?? "", v.reason)}
          >
            <Typography.Paragraph type="secondary">{editing.description}</Typography.Paragraph>
            <Form.Item name="value" label={tr("值（{{value}}）", { value: TYPE_HINT[editing.valueType ?? ""] ?? editing.valueType })}>
              {editing.valueType === "BOOL" ? (
                <Select options={[{ value: "true" }, { value: "false" }]} />
              ) : editing.valueType === "JSON" ? (
                <Input.TextArea rows={6} />
              ) : (
                <Input />
              )}
            </Form.Item>
            <Form.Item name="reason" label={tr("修改原因（进审计，可选）")}>
              <Input maxLength={200} />
            </Form.Item>
            <Button type="primary" htmlType="submit">
              {tr("保存")}</Button>
          </Form>
        )}
      </Modal>

      <Modal title={tr("灰度规则 {{value}}", { value: editingRules?.key ?? "" })} open={!!editingRules} onCancel={() => setEditingRules(undefined)} footer={null} destroyOnHidden>
        {editingRules && (
          <Form
            layout="vertical"
            initialValues={{ rules: editingRules.rules ?? "" }}
            onFinish={(v: { rules?: string; reason?: string }) =>
              confirmFlag(editingRules, editingRules.enabled ?? false, v.rules?.trim() ? v.rules.trim() : undefined, v.reason)
            }
          >
            <Typography.Paragraph type="secondary">
              {tr("JSON：{\"envs\":[\"prod\"],\"userIds\":[1],\"sellerIds\":[1],\"percentage\":20}；留空 = 打开后全量生效。")}
            </Typography.Paragraph>
            <Form.Item name="rules" label={tr("规则")}>
              <Input.TextArea rows={4} />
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
