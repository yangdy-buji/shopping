import { useQuery } from "@tanstack/react-query";
import {
  Drawer,
  Input,
  Space,
  Table,
  Typography,
} from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { adminApi, type SearchOpsSynonym } from "../../api";
import { t } from "../../i18n";
import {
  statusTag,
  nextStatus,
  fmt,
  useSave,
} from "./searchOpsShared";

/** 搜索运营“同义词”页签（从 SearchOpsPage 拆出）。 */
export function SynonymsTab() {
  const save = useSave("search-ops-synonyms");
  const { data, isLoading } = useQuery({ queryKey: ["search-ops-synonyms"], queryFn: () => adminApi.searchOpsListSynonyms() });
  const [editing, setEditing] = useState<SearchOpsSynonym | "new" | null>(null);
  const [form] = Form.useForm<{ terms: string }>();
  const open = (r: SearchOpsSynonym | "new") => {
    setEditing(r);
    form.setFieldsValue({ terms: r === "new" ? "" : r.terms });
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{t("一组等价词，逗号分隔。保存后要重建索引才生效：每天 04:20（站点业务日时区）自动重建，或点“立即生效”（几分钟）。")}</Typography.Text>
      <Space>
        <Button type="primary" onClick={() => open("new")}>
          {t("新建同义词")}</Button>
        <Button onClick={() => void save(() => adminApi.searchOpsApplySynonyms(), t("已开始重建索引，几分钟后生效"))}>{t("立即生效（重建索引）")}</Button>
      </Space>
      <Table
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        loading={isLoading}
        dataSource={data ?? []}
        pagination={false}
        columns={[
          { title: t("等价词"), dataIndex: "terms" },
          { title: t("状态"), dataIndex: "status", width: 100, render: statusTag },
          { title: t("更新时间"), dataIndex: "updatedAt", width: 170, render: fmt },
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
                    void save(() => adminApi.searchOpsUpdateSynonym(r.id as string, { terms: r.terms, status: nextStatus(r.status), version: r.version }))
                  }
                >
                  {r.status === "ACTIVE" ? t("下线") : t("启用")}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Drawer title={editing === "new" ? t("新建同义词") : t("编辑同义词")} open={editing !== null} onClose={() => setEditing(null)} destroyOnClose>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            const row = editing;
            const ok = await save(() =>
              row === "new" || row === null
                ? adminApi.searchOpsCreateSynonym({ terms: v.terms, status: "ACTIVE" })
                : adminApi.searchOpsUpdateSynonym(row.id as string, { terms: v.terms, status: row.status, version: row.version }),
            );
            if (ok) setEditing(null);
          }}
        >
          <Form.Item name="terms" label={t("等价词")} rules={[{ required: true, message: t("请填写至少两个词") }]} extra={t("如 tumbler, travel mug")}>
            <Input />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存")}</Button>
        </Form>
      </Drawer>
    </Space>
  );
}
