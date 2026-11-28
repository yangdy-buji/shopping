import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Drawer, Form, Image, Input, Rate, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { useStaffSession } from "../../session";
import {
  REJECT_REASON,
  RELATION,
  REVIEW_STATUS,
  RULE_CODE,
  reviewApi,
  time,
  type ReviewDetail,
  type ReviewFilter,
  type ReviewRow,
  type ReviewTask,
} from "./reviewApi";
import { t } from "../../i18n";

/**
 * 评价管理（迭代 5 切片 5B，变更 iteration-5 #53）：审核队列（待审核评价、待审核图片、有未处理举报的评价，先到先审）、全部评价、
 * 详情抽屉（图片、历史版本、审核留痕、举报）与操作：通过（可逐张驳回图片）/ 不通过（按公开的评价规则选原因，与星级无关）、
 * 作者身份标注（员工 / 关联方须披露）、商家回复（每条一条，可修改）。商家不能删除或隐藏评价。
 */
export function CustomerReviewsPage() {
  const [tab, setTab] = useState("queue");
  const [openId, setOpenId] = useState<string>();
  const perms = useStaffSession().data?.permissions ?? [];
  const canModerate = perms.includes("*") || perms.includes("review:moderate");
  return (
    <Card title={t("评价管理")}>
      <Tabs
        activeKey={canModerate ? tab : "all"}
        onChange={setTab}
        items={[
          ...(canModerate
            ? [{ key: "queue", label: t("审核队列"), children: <QueueTab onOpen={setOpenId} /> }]
            : []),
          { key: "all", label: t("全部评价"), children: <AllTab onOpen={setOpenId} /> },
        ]}
      />
      {openId && <DetailDrawer id={openId} canModerate={canModerate} onClose={() => setOpenId(undefined)} />}
    </Card>
  );
}

function QueueTab({ onOpen }: { onOpen: (id: string) => void }) {
  const [page, setPage] = useState(1);
  const q = useQuery({ queryKey: ["cr-queue", page], queryFn: () => reviewApi.queue(page) });
  return (
    <Table<ReviewTask>
      rowKey="reviewId"
      size="middle"
      sticky={{ offsetHeader: 56 }}
      scroll={{ x: 1100, y: "calc(100vh - 400px)" }}
      loading={q.isLoading}
      dataSource={q.data?.items ?? []}
      pagination={{ current: page, total: q.data?.total ?? 0, pageSize: 20, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
      columns={[
        { title: t("评价"), dataIndex: "reviewId", width: 200, render: (v: string, r) => <a onClick={() => onOpen(v)}>{r.followUp ? t("{{v}}（追评）", { v }) : v}</a> },
        { title: t("商品"), dataIndex: "title", width: 200, ellipsis: true },
        { title: t("星级"), dataIndex: "rating", width: 80, render: (v?: number) => (v ? t("{{v}} 星", { v }) : "—") },
        { title: t("内容"), dataIndex: "content", ellipsis: true },
        {
          title: t("待处理"),
          width: 240,
          render: (_, r) => (
            <Space wrap>
              {r.status === "PENDING" && <Tag color="orange">{t("待审核")}</Tag>}
              {(r.pendingImageCount ?? 0) > 0 && <Tag color="blue">{t("图片")}{" "}{r.pendingImageCount}</Tag>}
              {(r.reportCount ?? 0) > 0 && <Tag color="red">{t("举报")}{" "}{r.reportCount}</Tag>}
              {(r.ruleCodes ?? []).map((c) => (
                <Tag key={c}>{RULE_CODE[c] ?? c}</Tag>
              ))}
            </Space>
          ),
        },
        { title: t("提交时间"), dataIndex: "createdAt", width: 170, render: time },
      ]}
    />
  );
}

function AllTab({ onOpen }: { onOpen: (id: string) => void }) {
  const [filter, setFilter] = useState<ReviewFilter>({});
  const [page, setPage] = useState(1);
  const q = useQuery({ queryKey: ["cr-list", filter, page], queryFn: () => reviewApi.list(filter, page) });
  return (
    <>
      <Form
        layout="inline"
        style={{ marginBottom: 16, rowGap: 12 }}
        onFinish={(v: ReviewFilter) => {
          setPage(1);
          setFilter({ ...v });
        }}
      >
        <Form.Item name="status" label={t("状态")}>
          <Select
            allowClear
            aria-label={t("状态")}
            placeholder={t("全部")}
            style={{ width: 160 }}
            options={Object.entries(REVIEW_STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Form.Item name="star" label={t("星级")}>
          <Select
            allowClear
            aria-label={t("星级")}
            placeholder={t("全部")}
            style={{ width: 160 }}
            options={[5, 4, 3, 2, 1].map((n) => ({ value: n, label: t("{{n}} 星", { n }) }))}
          />
        </Form.Item>
        <Form.Item name="replied" label={t("回复")}>
          <Select
            allowClear
            aria-label={t("回复")}
            placeholder={t("全部")}
            style={{ width: 160 }}
            options={[
              { value: "false", label: t("未回复") },
              { value: "true", label: t("已回复") },
            ]}
          />
        </Form.Item>
        <Form.Item name="familyId" label={t("款 ID")}>
          <Input allowClear style={{ width: 200 }} />
        </Form.Item>
        <Button type="primary" htmlType="submit">{t("查询")}</Button>
      </Form>
      <Table<ReviewRow>
        rowKey="reviewId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1100, y: "calc(100vh - 450px)" }}
        loading={q.isLoading}
        dataSource={q.data?.items ?? []}
        pagination={{ current: page, total: q.data?.total ?? 0, pageSize: 20, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          { title: t("评价"), dataIndex: "reviewId", width: 200, render: (v: string) => <a onClick={() => onOpen(v)}>{v}</a> },
          { title: t("商品"), dataIndex: "title", width: 200, ellipsis: true },
          { title: t("星级"), dataIndex: "rating", width: 80, render: (v?: number) => (v ? t("{{v}} 星", { v }) : t("追评")) },
          { title: t("内容"), dataIndex: "content", ellipsis: true },
          {
            title: t("状态"),
            dataIndex: "status",
            width: 100,
            render: (v: string) => <Tag color={REVIEW_STATUS[v]?.color}>{REVIEW_STATUS[v]?.label ?? v}</Tag>,
          },
          {
            title: t("标注"),
            width: 200,
            render: (_, r) => (
              <Space>
                {r.incentivized && <Tag color="purple">{t("激励评价")}</Tag>}
                {r.authorRelation && r.authorRelation !== "BUYER" && <Tag color="gold">{RELATION[r.authorRelation]}</Tag>}
                {r.reply && <Tag>{t("已回复")}</Tag>}
              </Space>
            ),
          },
          { title: t("提交时间"), dataIndex: "createdAt", width: 170, render: time },
        ]}
      />
    </>
  );
}

function DetailDrawer({ id, canModerate, onClose }: { id: string; canModerate: boolean; onClose: () => void }) {
  const qc = useQueryClient();
  const { message } = App.useApp();
  const perms = useStaffSession().data?.permissions ?? [];
  const canReply = perms.includes("*") || perms.includes("review:reply");
  const q = useQuery({ queryKey: ["cr-detail", id], queryFn: () => reviewApi.detail(id) });
  const [reason, setReason] = useState<string>();
  const [rejectedImages, setRejectedImages] = useState<string[]>([]);
  const [reply, setReply] = useState<string>();
  const [busy, setBusy] = useState(false);
  const d: ReviewDetail | undefined = q.data;
  const r = d?.review;

  const run = async (fn: () => Promise<unknown>, ok: string) => {
    setBusy(true);
    try {
      await fn();
      message.success(ok);
      await Promise.all([
        qc.invalidateQueries({ queryKey: ["cr-detail", id] }),
        qc.invalidateQueries({ queryKey: ["cr-queue"] }),
        qc.invalidateQueries({ queryKey: ["cr-list"] }),
      ]);
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Drawer open width={720} title={t("评价 {{id}}", { id })} onClose={onClose}>
      {!r ? null : (
        <Space direction="vertical" style={{ width: "100%" }} size="large">
          <div>
            <Typography.Title level={5}>{r.title}</Typography.Title>
            <Space wrap>
              {r.rating != null && <Rate disabled value={r.rating} />}
              <Tag color={REVIEW_STATUS[r.status ?? ""]?.color}>{REVIEW_STATUS[r.status ?? ""]?.label}</Tag>
              {r.incentivized && <Tag color="purple">{t("激励评价（")}{d?.incentiveSource}）</Tag>}
              <Tag>{RELATION[r.authorRelation ?? "BUYER"]}</Tag>
              <span>
                {r.nickname} {" "}{t("· 买家")}{" "}{r.userId} {" "}{t("· 订单")}{" "}{d?.orderNo ?? "—"}
              </span>
            </Space>
            <Typography.Paragraph style={{ whiteSpace: "pre-line", marginTop: 8 }}>{r.content}</Typography.Paragraph>
            {r.rejectReason && <p>{t("未通过原因：")}{REJECT_REASON[r.rejectReason] ?? r.rejectReason}</p>}
            {d?.followUp && (
              <Typography.Paragraph type="secondary">
                {t("追评（")}{REVIEW_STATUS[d.followUp.status ?? ""]?.label}）：{d.followUp.content}
              </Typography.Paragraph>
            )}
          </div>
          {(d?.images ?? []).length > 0 && (
            <div>
              <Typography.Text strong>{t("图片")}</Typography.Text>
              <Space wrap>
                {d!.images!.map((img) => (
                  <Space key={img.imageId} direction="vertical">
                    {img.url && <Image width={96} src={img.url} alt={t("图片 {{imageId}}", { imageId: img.imageId })} />}
                    <Tag>{img.status}</Tag>
                    {img.status === "PENDING" && canModerate && (
                      <Checkbox
                        checked={rejectedImages.includes(img.imageId ?? "")}
                        onChange={(e) =>
                          setRejectedImages((s) =>
                            e.target.checked ? [...s, img.imageId ?? ""] : s.filter((x) => x !== img.imageId),
                          )
                        }
                      >
                        {t("驳回此图")}</Checkbox>
                    )}
                  </Space>
                ))}
              </Space>
            </div>
          )}
          {canModerate && r.status !== "DELETED" && (
            <Card size="small" title={t("审核（标准与星级无关）")}>
              <Space wrap>
                <Button type="primary" loading={busy} onClick={() => run(() => reviewApi.decide(id, true, undefined, rejectedImages), t("已通过"))}>
                  {t("通过")}</Button>
                <Select
                  aria-label={t("不通过原因")}
                  placeholder={t("不通过原因")}
                  style={{ width: 200 }}
                  value={reason}
                  onChange={setReason}
                  options={Object.entries(REJECT_REASON).map(([value, label]) => ({ value, label }))}
                />
                <Button danger disabled={!reason} loading={busy} onClick={() => run(() => reviewApi.decide(id, false, reason), t("已标记为不通过"))}>
                  {t("不通过")}</Button>
                <Select
                  aria-label={t("作者身份")}
                  style={{ width: 140 }}
                  value={r.authorRelation}
                  onChange={(v: string) => run(() => reviewApi.relation(id, v), t("已更新作者身份"))}
                  options={Object.entries(RELATION).map(([value, label]) => ({ value, label }))}
                />
              </Space>
            </Card>
          )}
          {canReply && r.status === "PUBLISHED" && !r.followUp && (
            <Card size="small" title={t("商家回复")}>
              <Input.TextArea
                aria-label={t("回复内容")}
                rows={3}
                maxLength={2000}
                value={reply ?? r.reply ?? ""}
                onChange={(e) => setReply(e.target.value)}
              />
              <Button style={{ marginTop: 8 }} loading={busy} onClick={() => run(() => reviewApi.reply(id, reply ?? r.reply ?? ""), t("已回复"))}>
                {r.reply ? t("修改回复") : t("回复")}
              </Button>
            </Card>
          )}
          <Tabs
            items={[
              {
                key: "mod",
                label: t("审核记录"),
                children: (
                  <Table
                    size="small"
                    rowKey={(m) => `${m.stage}-${m.createdAt}`}
                    pagination={false}
                    dataSource={d?.moderations ?? []}
                    columns={[
                      { title: t("阶段"), dataIndex: "stage" },
                      { title: t("结果"), dataIndex: "result" },
                      { title: t("命中规则"), dataIndex: "ruleCodes", render: (v?: string[]) => (v ?? []).map((c) => RULE_CODE[c] ?? c).join("、") },
                      { title: t("原因"), dataIndex: "reasonCode", render: (v?: string) => (v ? (REJECT_REASON[v] ?? v) : "—") },
                      { title: t("操作人"), dataIndex: "operatorId", render: (v?: string) => v ?? t("系统") },
                      { title: t("时间"), dataIndex: "createdAt", render: time },
                    ]}
                  />
                ),
              },
              {
                key: "rev",
                label: t("历史版本（{{value}}）", { value: d?.revisions?.length ?? 0 }),
                children: (
                  <Table
                    size="small"
                    rowKey={(v) => `${v.createdAt}`}
                    pagination={false}
                    dataSource={d?.revisions ?? []}
                    columns={[
                      { title: t("星级"), dataIndex: "rating" },
                      { title: t("内容"), dataIndex: "content" },
                      { title: t("时间"), dataIndex: "createdAt", render: time },
                    ]}
                  />
                ),
              },
              {
                key: "rep",
                label: t("举报（{{value}}）", { value: d?.reports?.length ?? 0 }),
                children: (
                  <Table
                    size="small"
                    rowKey={(v) => `${v.reason}-${v.createdAt}`}
                    pagination={false}
                    dataSource={d?.reports ?? []}
                    columns={[
                      { title: t("原因"), dataIndex: "reason" },
                      { title: t("状态"), dataIndex: "status" },
                      { title: t("时间"), dataIndex: "createdAt", render: time },
                    ]}
                  />
                ),
              },
            ]}
          />
        </Space>
      )}
    </Drawer>
  );
}
