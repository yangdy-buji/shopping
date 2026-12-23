import { moneyText } from "../../site";
import { ArrowDownOutlined, ArrowUpOutlined } from "@ant-design/icons";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Drawer, Form, Input, InputNumber, List, Modal, Radio, Select, Space, Table, Tag, Tooltip, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { adminApi, type FloorItem, type FloorType, type SaveFloorRequest } from "../../api";
import { t as tr } from "../../i18n";
import { useCloseGuard } from "../../ui/useCloseGuard";
import { formatSiteTime } from "../../siteTime";
import { AnnouncementCard } from "./AnnouncementCard";
import { HeroCard } from "./HeroCard";

/**
 * 前台导购 / 首页配置（管理后台 #3）：楼层新建与编辑（草稿）、发布、下线、上下移动、定时上下线（开始 / 结束时间）与按时刻预览。
 * 已发布楼层修改后立即生效；保存时后端校验内容（Banner 链接只允许站内路径或 https）。
 */
const TYPE_LABELS: Record<FloorType, string> = {
  BANNER: "Banner",
  CATEGORY_ENTRY: tr("类目入口"),
  PRODUCT_LIST: tr("商品楼层"),
  RECENTLY_VIEWED: tr("最近浏览"),
  COUPON_ENTRY: tr("优惠券入口"),
  // 顶部公告不是楼层：在本页上方的“顶部公告”卡片里维护（AnnouncementCard），楼层类型下拉里不出现
  ANNOUNCEMENT: tr("顶部公告"),
  HERO: tr("首屏文案"),
};
const STATUS: Record<string, { label: string; color: string }> = {
  DRAFT: { label: tr("草稿"), color: "default" },
  PUBLISHED: { label: tr("已发布"), color: "green" },
  OFFLINE: { label: tr("已下线"), color: "red" },
};
const SORTS = [
  { value: "RELEVANCE", label: tr("综合") },
  { value: "SALES", label: tr("销量") },
  { value: "PRICE_ASC", label: tr("价格从低到高") },
  { value: "PRICE_DESC", label: tr("价格从高到低") },
  { value: "NEWEST", label: tr("新品") },
];

export interface FloorFormValues {
  type: FloorType;
  title?: string;
  startAt?: string;
  endAt?: string;
  banners?: { image?: string; alt?: string; link?: string }[];
  categoryIds?: string[];
  productMode?: "ids" | "query";
  productIds?: string[];
  keyword?: string;
  categoryId?: string;
  sort?: string;
  limit?: number;
}

/** ISO 时间 → datetime-local 输入框的值（本地时区）。 */
export function toLocalInput(iso?: string): string | undefined {
  if (!iso) return undefined;
  const d = new Date(iso);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function toIso(local?: string): string | undefined {
  return local ? new Date(local).toISOString() : undefined;
}

type Content = Record<string, unknown>;

export function toFormValues(f: FloorItem): FloorFormValues {
  const c = (f.content ?? {}) as Content;
  const query = (c.query ?? {}) as Content;
  return {
    type: f.type ?? "BANNER",
    title: f.title,
    startAt: toLocalInput(f.startAt),
    endAt: toLocalInput(f.endAt),
    banners: (c.items as FloorFormValues["banners"]) ?? [{}],
    categoryIds: (c.categoryIds as string[]) ?? [],
    productMode: c.query ? "query" : "ids",
    productIds: (c.productIds as string[]) ?? [],
    keyword: query.keyword as string | undefined,
    categoryId: query.categoryId as string | undefined,
    sort: (query.sort as string) ?? "RELEVANCE",
    limit: (c.limit as number) ?? 12,
  };
}

export function toRequest(v: FloorFormValues, version?: number): SaveFloorRequest {
  let content: Content = {};
  if (v.type === "BANNER") {
    content = { items: (v.banners ?? []).map((b) => ({ image: b.image, alt: b.alt, ...(b.link ? { link: b.link } : {}) })) };
  } else if (v.type === "CATEGORY_ENTRY") {
    content = { categoryIds: v.categoryIds ?? [] };
  } else if (v.type === "PRODUCT_LIST") {
    content =
      v.productMode === "query"
        ? {
            query: { ...(v.keyword ? { keyword: v.keyword } : {}), ...(v.categoryId ? { categoryId: v.categoryId } : {}), sort: v.sort ?? "RELEVANCE" },
            limit: v.limit ?? 12,
          }
        : { productIds: v.productIds ?? [] };
  }
  return { page: "HOME", type: v.type, title: v.title || undefined, content, startAt: toIso(v.startAt), endAt: toIso(v.endAt), version };
}

function schedule(f: FloorItem) {
  if (!f.startAt && !f.endAt) return tr("长期");
  const fmt = (s?: string) => (s ? formatSiteTime(s) : "—");
  return tr("{{fmt}} 至 {{fmt2}}", { fmt: fmt(f.startAt), fmt2: fmt(f.endAt) });
}

export function HomeConfigPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<FloorItem | "new">();
  const [previewAt, setPreviewAt] = useState<string>();
  const [previewOpen, setPreviewOpen] = useState(false);
  const floors = useQuery({ queryKey: ["cms-floors"], queryFn: () => adminApi.floors() });
  const preview = useQuery({
    queryKey: ["cms-preview", previewAt],
    queryFn: () => adminApi.previewHome("HOME", toIso(previewAt)),
    enabled: previewOpen,
  });
  const list = floors.data ?? [];
  const current = editing === "new" ? undefined : editing;
  // 楼层表单改过没保存就关弹窗先确认（外部 review 2026-12-19）
  const [dirty, setDirty] = useState(false);
  const endEditing = () => {
    setDirty(false);
    setEditing(undefined);
  };
  const closeEditing = useCloseGuard(dirty, endEditing);

  const run = async (action: () => Promise<unknown>, ok: string) => {
    try {
      await action();
      message.success(ok);
      qc.invalidateQueries({ queryKey: ["cms-floors"] });
      qc.invalidateQueries({ queryKey: ["cms-preview"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };

  const move = (index: number, delta: number) => {
    const ids = list.map((f) => f.id!);
    const [id] = ids.splice(index, 1);
    ids.splice(index + delta, 0, id);
    return run(() => adminApi.reorderFloors("HOME", ids), tr("已调整顺序"));
  };

  return (
    <>
    <AnnouncementCard />
    <HeroCard />
    <Card
      title={tr("首页配置")}
      extra={
        <Space>
          <Button onClick={() => setPreviewOpen(true)}>{tr("预览")}</Button>
          <Button type="primary" onClick={() => setEditing("new")}>
            {tr("新建楼层")}</Button>
        </Space>
      }
    >
      <Table<FloorItem>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 314px)" }}
        loading={floors.isPending}
        dataSource={list}
        pagination={false}
        columns={[
          { title: tr("类型"), dataIndex: "type", render: (t: FloorType) => TYPE_LABELS[t] ?? t },
          { title: tr("标题"), dataIndex: "title" },
          { title: tr("状态"), dataIndex: "status", render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag> },
          { title: tr("上下线时间"), render: (_, f) => schedule(f) },
          {
            title: tr("操作"),
            render: (_, f, i) => (
              <Space size={0}>
                <Button type="link" size="small" onClick={() => setEditing(f)}>
                  {tr("编辑")}</Button>
                {f.status !== "PUBLISHED" && (
                  <Button type="link" size="small" onClick={() => run(() => adminApi.publishFloor(f.id!, f.version ?? 0), tr("已发布"))}>
                    {tr("发布")}</Button>
                )}
                {f.status !== "OFFLINE" && (
                  <Button type="link" size="small" danger onClick={() => run(() => adminApi.offlineFloor(f.id!, f.version ?? 0), tr("已下线"))}>
                    {tr("下线")}</Button>
                )}
                {/* 调整顺序用图标按钮，文字按钮最多 3 个（编辑 / 发布 / 下线） */}
                <Tooltip title={tr("上移")}>
                  <Button type="text" size="small" icon={<ArrowUpOutlined />} disabled={i === 0} onClick={() => move(i, -1)} aria-label={tr("上移 {{value}}", { value: f.title ?? TYPE_LABELS[f.type!] })} />
                </Tooltip>
                <Tooltip title={tr("下移")}>
                  <Button type="text" size="small" icon={<ArrowDownOutlined />} disabled={i === list.length - 1} onClick={() => move(i, 1)} aria-label={tr("下移 {{value}}", { value: f.title ?? TYPE_LABELS[f.type!] })} />
                </Tooltip>
              </Space>
            ),
          },
        ]}
      />
      <Modal
        title={current ? tr("编辑楼层") : tr("新建楼层")}
        open={!!editing}
        onCancel={closeEditing}
        footer={null}
        destroyOnHidden
        width={720}
      >
        <FloorForm
          onDirty={() => setDirty(true)}
          initial={current ? toFormValues(current) : { type: "BANNER", banners: [{}], productMode: "ids", sort: "RELEVANCE", limit: 12 }}
          onSubmit={async (v) => {
            try {
              if (current) await adminApi.updateFloor(current.id!, toRequest(v, current.version));
              else await adminApi.createFloor(toRequest(v));
              endEditing();
              message.success(tr("已保存"));
              qc.invalidateQueries({ queryKey: ["cms-floors"] });
            } catch (e) {
              message.error(errorMessage(e, tr("保存失败")));
            }
          }}
        />
      </Modal>
      <Drawer title={tr("首页预览（含草稿）")} open={previewOpen} onClose={() => setPreviewOpen(false)} size={520}>
        <Space direction="vertical" style={{ width: "100%" }}>
          <label>
            {tr("预览时刻：")}<Input type="datetime-local" aria-label={tr("预览时刻")} value={previewAt ?? ""} onChange={(e) => setPreviewAt(e.target.value || undefined)} />
          </label>
          <List
            loading={preview.isPending && previewOpen}
            dataSource={preview.data?.floors ?? []}
            locale={{ emptyText: tr("该时刻没有可展示的楼层") }}
            renderItem={(f) => (
              <List.Item>
                <List.Item.Meta
                  title={`${TYPE_LABELS[f.type!] ?? f.type}${f.title ? `：${f.title}` : ""}`}
                  description={
                    <Typography.Text type="secondary">
                      {f.banners?.map((b) => b.alt).join("、")}
                      {f.categoryNames?.join("、")}
                      {f.items?.map((it) => `${it.title}${it.minPrice?.amount ? ` ${moneyText(it.minPrice)}` : ""}`).join("、")}
                    </Typography.Text>
                  }
                />
              </List.Item>
            )}
          />
        </Space>
      </Drawer>
    </Card>
    </>
  );
}

function FloorForm({ initial, onSubmit, onDirty }: { initial: FloorFormValues; onSubmit: (v: FloorFormValues) => Promise<void>; onDirty: () => void }) {
  const [form] = Form.useForm<FloorFormValues>();
  const type = Form.useWatch("type", form) ?? initial.type;
  const mode = Form.useWatch("productMode", form) ?? initial.productMode;
  return (
    <Form form={form} layout="vertical" initialValues={initial} onValuesChange={onDirty} onFinish={onSubmit}>
      <Form.Item label={tr("楼层类型")} name="type" rules={[{ required: true }]}>
        <Select
          options={Object.entries(TYPE_LABELS)
            .filter(([value]) => value !== "ANNOUNCEMENT" && value !== "HERO")
            .map(([value, label]) => ({ value, label }))}
        />
      </Form.Item>
      <Form.Item label={tr("标题")} name="title">
        <Input maxLength={128} />
      </Form.Item>
      <Space>
        <Form.Item label={tr("开始时间")} name="startAt">
          <Input type="datetime-local" />
        </Form.Item>
        <Form.Item label={tr("结束时间")} name="endAt">
          <Input type="datetime-local" />
        </Form.Item>
      </Space>
      {type === "BANNER" && (
        <Form.List name="banners">
          {(fields, { add, remove }) => (
            <>
              {fields.map((field, i) => (
                <Space key={field.key} align="baseline" wrap>
                  <Form.Item label={tr("图片 {{value}}", { value: i + 1 })} name={[field.name, "image"]} rules={[{ required: true, message: tr("请填写图片地址") }]}>
                    <Input placeholder="https://…" />
                  </Form.Item>
                  <Form.Item label={tr("替代文字 {{value}}", { value: i + 1 })} name={[field.name, "alt"]} rules={[{ required: true, message: tr("请填写替代文字") }]}>
                    <Input />
                  </Form.Item>
                  <Form.Item label={tr("链接 {{value}}", { value: i + 1 })} name={[field.name, "link"]}>
                    <Input placeholder={tr("/c/kitchen-1 或 https://…")} />
                  </Form.Item>
                  {fields.length > 1 && <Button onClick={() => remove(field.name)}>{tr("删除")}</Button>}
                </Space>
              ))}
              <Button onClick={() => add({})}>{tr("添加 Banner")}</Button>
            </>
          )}
        </Form.List>
      )}
      {type === "CATEGORY_ENTRY" && (
        <Form.Item label={tr("前台类目 ID")} name="categoryIds" rules={[{ required: true, message: tr("至少一个类目") }]}>
          <Select mode="tags" tokenSeparators={[",", " "]} placeholder={tr("输入类目 ID 后回车")} />
        </Form.Item>
      )}
      {type === "PRODUCT_LIST" && (
        <>
          <Form.Item label={tr("选品方式")} name="productMode">
            <Radio.Group
              options={[
                { value: "ids", label: tr("指定商品") },
                { value: "query", label: tr("按条件") },
              ]}
            />
          </Form.Item>
          {mode === "query" ? (
            <Space wrap>
              <Form.Item label={tr("关键词")} name="keyword">
                <Input />
              </Form.Item>
              <Form.Item label={tr("前台类目 ID")} name="categoryId">
                <Input />
              </Form.Item>
              <Form.Item label={tr("排序")} name="sort">
                <Select options={SORTS} style={{ width: 140 }} />
              </Form.Item>
              <Form.Item label={tr("数量")} name="limit">
                <InputNumber min={1} max={48} />
              </Form.Item>
            </Space>
          ) : (
            <Form.Item label={tr("产品 ID")} name="productIds" rules={[{ required: true, message: tr("至少一个商品") }]}>
              <Select mode="tags" tokenSeparators={[",", " "]} placeholder={tr("输入产品 ID 后回车")} />
            </Form.Item>
          )}
        </>
      )}
      {(type === "RECENTLY_VIEWED" || type === "COUPON_ENTRY") && (
        <Typography.Paragraph type="secondary">{tr("该楼层由买家端按客户端数据渲染，无需配置内容（一期买家端暂不展示）。")}</Typography.Paragraph>
      )}
      <Button type="primary" htmlType="submit">
        {tr("保存")}</Button>
    </Form>
  );
}
