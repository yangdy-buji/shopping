import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Form, Input, Modal, Select, Space, Switch, Table, Tag } from "antd";
import { useState } from "react";
import { useNavigate } from "react-router";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { PLATFORMS, POST_STATUSES, type PostRow, growthApi } from "./growthApi";
import { platformLabel, statusColor, statusLabel, time } from "./labels";

type CreateForm = { topic: string; productIds?: string; campaignId?: string; platforms: string[]; useAi: boolean };

/** 新建帖子：主题、引用商品、活动、目标平台；AI 生成创意与各平台变体（AI 不可用时给空白模板）。 */
function CreatePostModal({ open, onClose, aiOn }: { open: boolean; onClose: () => void; aiOn: boolean }) {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const [form] = Form.useForm<CreateForm>();
  const [busy, setBusy] = useState(false);
  const campaigns = useQuery({ queryKey: ["growth-campaigns"], queryFn: growthApi.campaigns });
  const accounts = useQuery({ queryKey: ["growth-accounts"], queryFn: growthApi.accounts });
  const submit = async () => {
    const v = await form.validateFields();
    const productIds = (v.productIds ?? "")
      .split(/[\s,，]+/)
      .map((s) => s.trim())
      .filter(Boolean);
    const accountIds = v.platforms.map(
      (p) => accounts.data?.find((a) => a.platform === p && a.status === "ACTIVE")?.accountId ?? "",
    );
    setBusy(true);
    try {
      const post = await growthApi.create({
        topic: v.topic,
        productIds,
        campaignId: v.campaignId,
        platforms: v.platforms,
        accountIds,
        useAi: v.useAi,
      });
      onClose();
      navigate(`/growth/posts/${post.postId}`);
    } catch (e) {
      message.error(errorMessage(e, t("生成失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open={open} title={t("新建帖子")} onCancel={onClose} onOk={submit} confirmLoading={busy} okText={t("生成草稿")} destroyOnHidden>
      <Form form={form} layout="vertical" initialValues={{ platforms: ["PINTEREST", "INSTAGRAM"], useAi: aiOn }}>
        <Form.Item name="topic" label={t("主题")} rules={[{ required: true, message: t("请填写主题") }]}>
          <Input maxLength={255} />
        </Form.Item>
        <Form.Item name="productIds" label={t("引用商品 ID（逗号分隔，最多 10 个）")}>
          <Input />
        </Form.Item>
        <Form.Item name="campaignId" label={t("活动")}>
          <Select
            allowClear
            options={(campaigns.data ?? []).map((c) => ({ value: c.campaignId, label: `${c.name}（${c.code}）` }))}
          />
        </Form.Item>
        <Form.Item name="platforms" label={t("目标平台")} rules={[{ required: true, message: t("请至少选择一个平台") }]}>
          <Checkbox.Group options={PLATFORMS.map((p) => ({ value: p, label: platformLabel(p) }))} />
        </Form.Item>
        <Form.Item name="useAi" label={t("用 AI 生成文案")} valuePropName="checked">
          <Switch disabled={!aiOn} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/**
 * 营销与导购 / 社媒帖子（平台 SPI 计划 G2；引流页「AI 内容生成、人工编辑与审核」）：帖子列表与新建。
 * 审核通过的帖子才进入发布队列（G3 发布）；待审核的在这里按状态筛选。
 */
export function PostsPage() {
  const navigate = useNavigate();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canEdit = perms.has("*") || perms.has("growth:edit");
  const status = useQuery({ queryKey: ["growth-status"], queryFn: growthApi.status });
  const [filter, setFilter] = useState<string | undefined>();
  const [keyword, setKeyword] = useState("");
  const [page, setPage] = useState(1);
  const [creating, setCreating] = useState(false);
  const list = useQuery({
    queryKey: ["growth-posts", filter, keyword, page],
    queryFn: () => growthApi.posts({ status: filter, keyword, page, size: 20 }),
  });
  const enabled = status.data?.enabled ?? false;
  return (
    <Card
      title={t("社媒帖子")}
      extra={
        <Space>
          <Button onClick={() => navigate("/growth/posts/performance")}>{t("帖子效果")}</Button>
          {canEdit ? (
            <Button type="primary" disabled={!enabled} onClick={() => setCreating(true)}>
              {t("新建帖子")}
            </Button>
          ) : null}
        </Space>
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {status.data && !enabled ? (
          <Alert type="info" showIcon message={t("社媒帖子功能未开启（开关 growth.enabled），当前只读。")} />
        ) : null}
        <Space wrap size={16}>
          <Select
            aria-label={t("状态")}
            allowClear
            placeholder={t("全部状态")}
            style={{ width: 200 }}
            value={filter}
            onChange={(v) => {
              setFilter(v);
              setPage(1);
            }}
            options={POST_STATUSES.map((s) => ({ value: s, label: statusLabel(s) }))}
          />
          <Input.Search
            aria-label={t("关键词")}
            placeholder={t("主题或标题")}
            allowClear
            style={{ width: 200 }}
            onSearch={(v) => {
              setKeyword(v);
              setPage(1);
            }}
          />
        </Space>
        <Table<PostRow>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: "max-content", y: "calc(100vh - 364px)" }}
          rowKey="postId"
          loading={list.isLoading}
          dataSource={list.data?.items ?? []}
          pagination={{ current: page, pageSize: 20, total: list.data?.total ?? 0, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
          columns={[
            { title: t("主题"), dataIndex: "topic", render: (v: string, r) => r.title || v },
            {
              title: t("平台"),
              dataIndex: "platforms",
              render: (ps: string[] = []) => ps.map((p) => <Tag key={p}>{platformLabel(p)}</Tag>),
            },
            { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={statusColor(s)}>{statusLabel(s)}</Tag> },
            { title: t("排期"), dataIndex: "scheduledAt", render: time },
            { title: t("更新时间"), dataIndex: "updatedAt", render: time },
            {
              title: t("操作"),
              key: "op",
              render: (_, r) => (
                <Button type="link" size="small" onClick={() => navigate(`/growth/posts/${r.postId}`)}>
                  {t("打开")}
                </Button>
              ),
            },
          ]}
        />
        <CreatePostModal open={creating} onClose={() => setCreating(false)} aiOn={status.data?.aiCreative ?? false} />
      </Space>
    </Card>
  );
}
