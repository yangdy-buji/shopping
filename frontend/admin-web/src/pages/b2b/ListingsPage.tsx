import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Button, Card, Input, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { ListingEditor } from "./ListingEditor";
import { LoadError } from "./LoadError";
import { Thumb } from "./Thumb";
import { LISTING_STATUS, LISTING_STATUS_COLOR, b2bApi, time, type B2bListing } from "./b2bApi";

const SIZE = 20;

/** B2B 展示商品列表（权限 b2b:listing）。列表不做发布判定（判定另开事务读产品状态，逐行调用太贵），判定只在编辑抽屉里看。 */
export function ListingsPage() {
  const [page, setPage] = useState(1);
  const [status, setStatus] = useState<string>();
  const [categoryId, setCategoryId] = useState<string>();
  const [input, setInput] = useState("");
  const [keyword, setKeyword] = useState("");
  const [editing, setEditing] = useState<string | "new">();
  const categories = useQuery({ queryKey: ["b2b-categories"], queryFn: b2bApi.categories });
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["b2b-listings", page, status, categoryId, keyword],
    queryFn: () => b2bApi.listings({ page, size: SIZE, status, categoryId, keyword }),
    placeholderData: keepPreviousData,
  });
  const catName = (id?: string) => {
    const c = categories.data?.find((x) => x.id === id);
    return c ? c.name?.zh || c.name?.en || c.slug : id;
  };

  return (
    <Card
      title={t("展示商品")}
      extra={
        <Button type="primary" onClick={() => setEditing("new")}>
          {t("新建展示商品")}
        </Button>
      }
    >
      <Space wrap align="center" style={{ marginBottom: 16 }}>
        <Input.Search
          allowClear
          aria-label={t("关键词")}
          placeholder={t("编号、标题或链接名")}
          value={input}
          onChange={(e) => setInput(e.target.value)}
          onSearch={(v) => {
            setKeyword(v.trim());
            setPage(1);
          }}
          style={{ width: 260 }}
          maxLength={100}
        />
        <Select
          allowClear
          aria-label={t("展示类目")}
          placeholder={t("展示类目")}
          style={{ width: 200 }}
          value={categoryId}
          options={(categories.data ?? []).map((c) => ({ value: c.id, label: c.name?.zh || c.name?.en || c.slug }))}
          onChange={(v) => {
            setCategoryId(v);
            setPage(1);
          }}
        />
        <Select
          allowClear
          aria-label={t("状态")}
          placeholder={t("状态")}
          style={{ width: 200 }}
          value={status}
          options={Object.entries(LISTING_STATUS).map(([value, l]) => ({ value, label: l }))}
          onChange={(v) => {
            setStatus(v);
            setPage(1);
          }}
        />
      </Space>
      {list.isError && <LoadError error={list.error} onRetry={() => void list.refetch()} />}
      <Table<B2bListing>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 354px)" }}
        loading={list.isPending}
        dataSource={list.data?.items ?? []}
        pagination={{ current: page, pageSize: SIZE, total: list.data?.total ?? 0, showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }), onChange: setPage }}
        columns={[
          { title: t("首图"), render: (_, r) => <Thumb url={r.media?.[0]?.url} alt={r.media?.[0]?.alt?.zh || r.media?.[0]?.alt?.en || r.refNo || ""} /> },
          { title: t("编号"), dataIndex: "refNo" },
          {
            title: t("标题"),
            render: (_, r) => (
              <div>
                <div>{r.content?.title?.zh || "—"}</div>
                <div style={{ color: "var(--ant-color-text-secondary, #666)" }}>{r.content?.title?.en || "—"}</div>
              </div>
            ),
          },
          { title: t("链接名"), dataIndex: "slug", render: (s: string) => <code>{s}</code> },
          { title: t("展示类目"), dataIndex: "categoryId", render: catName },
          { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={LISTING_STATUS_COLOR[s]}>{label(LISTING_STATUS, s)}</Tag> },
          { title: t("更新时间"), dataIndex: "updatedAt", render: time },
          {
            title: t("操作"),
            render: (_, r) => (
              <Button type="link" size="small" onClick={() => setEditing(r.id)} aria-label={t("编辑 {{slug}}", { slug: r.refNo ?? "" })}>
                {t("编辑")}
              </Button>
            ),
          },
        ]}
      />
      {editing && <ListingEditor listingId={editing === "new" ? undefined : editing} onClose={() => setEditing(undefined)} />}
    </Card>
  );
}
