import { useQuery } from "@tanstack/react-query";
import {
  Drawer,
  Input,
  InputNumber,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { toLocalInput } from "./HomeConfigPage";
import { adminApi, type SearchOpsHotTerm, type SearchOpsSuggestTerm } from "../../api";
import { t } from "../../i18n";
import {
  statusTag,
  nextStatus,
  windowIso,
  useSave,
} from "./searchOpsShared";

/** 搜索运营“热搜”与“联想词”页签（从 SearchOpsPage 拆出）。 */
export function HotTab() {
  const save = useSave("search-ops-hot");
  const { data, isLoading } = useQuery({ queryKey: ["search-ops-hot"], queryFn: () => adminApi.searchOpsListHotTerms() });
  const [editing, setEditing] = useState<SearchOpsHotTerm | "new" | null>(null);
  const [form] = Form.useForm<{ term: string; sort: number; startAt?: string; endAt?: string }>();
  const open = (r: SearchOpsHotTerm | "new") => {
    setEditing(r);
    form.setFieldsValue(r === "new" ? { term: "", sort: 100, startAt: "", endAt: "" } : { term: r.term, sort: r.sort, startAt: toLocalInput(r.startAt) ?? "", endAt: toLocalInput(r.endAt) ?? "" });
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{t("运营配置的词排在前面（排序值小的优先）；统计合成的词每天 03:40（站点业务日时区）按近 7 天更新，只能上下线，下线后不会被重新启用。")}</Typography.Text>
      <Button type="primary" onClick={() => open("new")}>
        {t("新建热搜词")}</Button>
      <Table
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        loading={isLoading}
        dataSource={data ?? []}
        pagination={false}
        columns={[
          { title: t("词"), dataIndex: "term" },
          { title: t("来源"), dataIndex: "source", width: 100, render: (s: string) => (s === "STAT" ? <Tag color="blue">{t("统计")}</Tag> : <Tag>{t("运营")}</Tag>) },
          { title: t("排序"), dataIndex: "sort", width: 80 },
          { title: t("状态"), dataIndex: "status", width: 100, render: statusTag },
          {
            title: t("操作"),
            width: 150,
            render: (_, r) => (
              <Space>
                {r.source !== "STAT" && (
                  <Button type="link" size="small" onClick={() => open(r)}>
                    {t("编辑")}</Button>
                )}
                <Button
                  type="link"
                  size="small"
                  onClick={() =>
                    void save(() =>
                      adminApi.searchOpsUpdateHotTerm(r.id as string, { term: r.term, sort: r.sort, startAt: r.startAt, endAt: r.endAt, status: nextStatus(r.status), version: r.version }),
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
      <Drawer title={editing === "new" ? t("新建热搜词") : t("编辑热搜词")} open={editing !== null} onClose={() => setEditing(null)} destroyOnClose>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            const row = editing;
            const ok = await save(() =>
              row === "new" || row === null
                ? adminApi.searchOpsCreateHotTerm({ term: v.term, sort: v.sort, startAt: windowIso(v.startAt), endAt: windowIso(v.endAt), status: "ACTIVE" })
                : adminApi.searchOpsUpdateHotTerm(row.id as string, { term: v.term, sort: v.sort, startAt: windowIso(v.startAt), endAt: windowIso(v.endAt), status: row.status, version: row.version }),
            );
            if (ok) setEditing(null);
          }}
        >
          <Form.Item name="term" label={t("词")} rules={[{ required: true, message: t("请填写词") }]}>
            <Input />
          </Form.Item>
          <Form.Item name="sort" label={t("排序（小的优先）")} rules={[{ required: true, message: t("请填写排序") }]}>
            <InputNumber min={0} max={999} style={{ width: "100%" }} />
          </Form.Item>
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

export function SuggestTab() {
  const save = useSave("search-ops-suggest");
  const { data, isLoading } = useQuery({ queryKey: ["search-ops-suggest"], queryFn: () => adminApi.searchOpsListSuggestTerms() });
  const [editing, setEditing] = useState<SearchOpsSuggestTerm | "new" | null>(null);
  const [form] = Form.useForm<{ term: string; action: string; targetCategoryId?: string; weight: number }>();
  const open = (r: SearchOpsSuggestTerm | "new") => {
    setEditing(r);
    form.setFieldsValue(
      r === "new" ? { term: "", action: "ADD", targetCategoryId: "", weight: 100 } : { term: r.term, action: r.action, targetCategoryId: r.targetCategoryId ?? "", weight: r.weight },
    );
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{t("“增加”的词每 5 分钟同步到联想索引（可立即同步），排在商品标题联想之前；“隐藏”最迟 1 分钟生效，也作用于商品标题产生的联想与热搜。")}</Typography.Text>
      <Space>
        <Button type="primary" onClick={() => open("new")}>
          {t("新建联想词")}</Button>
        <Button onClick={() => void save(() => adminApi.searchOpsSyncSuggestTerms(), t("已同步"))}>{t("立即同步")}</Button>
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
          { title: t("词"), dataIndex: "term" },
          { title: t("动作"), dataIndex: "action", width: 90, render: (a: string) => (a === "HIDE" ? <Tag color="red">{t("隐藏")}</Tag> : <Tag color="blue">{t("增加")}</Tag>) },
          { title: t("直达前台类目"), dataIndex: "targetCategoryId", width: 140, render: (v?: string | null) => v ?? "—" },
          { title: t("权重"), dataIndex: "weight", width: 80 },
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
                      adminApi.searchOpsUpdateSuggestTerm(r.id as string, { term: r.term, action: r.action, targetCategoryId: r.targetCategoryId, weight: r.weight, status: nextStatus(r.status), version: r.version }),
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
      <Drawer title={editing === "new" ? t("新建联想词") : t("编辑联想词")} open={editing !== null} onClose={() => setEditing(null)} destroyOnClose>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            const row = editing;
            const body = { term: v.term, action: v.action, targetCategoryId: v.targetCategoryId || undefined, weight: v.weight };
            const ok = await save(() =>
              row === "new" || row === null
                ? adminApi.searchOpsCreateSuggestTerm({ ...body, status: "ACTIVE" })
                : adminApi.searchOpsUpdateSuggestTerm(row.id as string, { ...body, status: row.status, version: row.version }),
            );
            if (ok) setEditing(null);
          }}
        >
          <Form.Item name="term" label={t("词")} rules={[{ required: true, message: t("请填写词") }]}>
            <Input />
          </Form.Item>
          <Form.Item name="action" label={t("动作")} rules={[{ required: true }]}>
            <Select
              aria-label={t("联想动作")}
              options={[
                { value: "ADD", label: t("增加") },
                { value: "HIDE", label: t("隐藏") },
              ]}
            />
          </Form.Item>
          <Form.Item name="targetCategoryId" label={t("直达前台类目 ID（可选）")}>
            <Input />
          </Form.Item>
          <Form.Item name="weight" label={t("权重（1–1000，越大越靠前）")} rules={[{ required: true, message: t("请填写权重") }]}>
            <InputNumber min={1} max={1000} style={{ width: "100%" }} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存")}</Button>
        </Form>
      </Drawer>
    </Space>
  );
}
