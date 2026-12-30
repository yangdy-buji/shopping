import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Descriptions, Image, Input, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { catalogApi, reviewApi, type BrandAuthItem, type OfferItem, type SubmissionItem } from "../../api";
import { categoryNames } from "./categoryNames";
import { OFFER_STATUS } from "./OffersPage";
import { t } from "../../i18n";
import { useChinaSite } from "../../site";
import { formatSiteTime } from "../../siteTime";

function useAct() {
  const { message } = App.useApp();
  return async (f: () => Promise<unknown>, done: () => void, ok = t("已处理")) => {
    try {
      await f();
      message.success(ok);
      done();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };
}

/** 驳回原因输入框（驳回须填写原因）。 */
function useReject() {
  const { modal } = App.useApp();
  return (title: string, onOk: (note: string) => Promise<void>) => {
    let note = "";
    modal.confirm({
      title,
      content: <Input.TextArea aria-label={t("驳回原因")} onChange={(e) => (note = e.target.value)} />,
      onOk: () => onOk(note),
    });
  };
}

/** 商品审核（管理后台 #18）：新产品与修改建议、商品内容审核、品牌授权审核、封禁与解封。 */
export function ReviewPage() {
  return (
    <Card title={t("商品审核")}>
      <Tabs
        items={[
          { key: "submissions", label: t("产品提交"), children: <SubmissionsTab /> },
          { key: "content", label: t("商品内容"), children: <ContentTab /> },
          { key: "brand", label: t("品牌授权"), children: <BrandAuthTab /> },
          { key: "ban", label: t("封禁管理"), children: <BanTab /> },
        ]}
      />
    </Card>
  );
}

/** 修改建议可改的产品字段（与后端 applyEdit 一致）的中文名；未登记的原样显示。 */
const EDIT_FIELDS: Record<string, string> = {
  title: t("标题"),
  modelNumber: t("型号"),
  mainImage: t("主图"),
  bulletPoints: t("卖点"),
  inTheBox: t("包装清单"),
  weightLb: t("重量（磅）"),
  taxCode: t("税码"),
  detailHtml: t("详情"),
};
const AUTH_TYPE: Record<string, string> = { BRAND_OWNER: t("品牌方"), AUTHORIZED_DEALER: t("授权经销商"), INVOICE: t("采购发票") };
const AUTH_STATUS: Record<string, { label: string; color?: string }> = {
  PENDING: { label: t("待审核"), color: "orange" },
  ACTIVE: { label: t("生效中"), color: "green" },
  EXPIRED: { label: t("已过期") },
  REVOKED: { label: t("已撤销"), color: "red" },
};
const SUBMISSION_STATUS: Record<string, { label: string; color?: string }> = {
  PENDING: { label: t("待审核"), color: "orange" },
  APPROVED: { label: t("已通过"), color: "green" },
  REJECTED: { label: t("已驳回"), color: "red" },
  WITHDRAWN: { label: t("已撤回") },
};
const text = (v: unknown): string => (typeof v === "string" ? v : Array.isArray(v) ? v.map(text).join("；") : JSON.stringify(v));
/** 列表页统一：sticky 表头、视口内滚动（变更 iteration-5 #797）。 */
const scrollY = { y: "calc(100vh - 420px)" };

function parsePayload(s: SubmissionItem): Record<string, unknown> | undefined {
  try {
    // 类目、品牌 ID 是 19 位数字，超出 JS 精度，先改成字符串再解析
    const p = JSON.parse((s.payload ?? "{}").replace(/"(categoryId|brandId)":\s*(\d+)/g, '"$1":"$2"')) as unknown;
    return p && typeof p === "object" && !Array.isArray(p) ? (p as Record<string, unknown>) : undefined;
  } catch {
    return undefined;
  }
}

function payloadSummary(s: SubmissionItem) {
  const p = parsePayload(s);
  if (!p) return s.payload;
  if (s.type === "EDIT_SUGGESTION") return Object.entries(p).map(([k, v]) => `${EDIT_FIELDS[k] ?? k} → ${text(v)}`).join("；");
  const first = ((p.variants as Record<string, string>[] | undefined) ?? [])[0] ?? {};
  return `${(p.familyName as string) ?? ""}：${first.title ?? ""}${first.gtin ? t("（GTIN {{gtin}}）", { gtin: first.gtin }) : ""}`;
}

type Variant = { title?: string; gtin?: string; modelNumber?: string; mainImage?: string; media?: { url?: string }[]; detailHtml?: string; bulletPoints?: string[]; weightLb?: number | string };

const KG_PER_LB = 0.45359237;

/** 商家填的描述是 HTML，只取文字，不执行里面的内容。 */
const plainText = (html?: string) => new DOMParser().parseFromString((html ?? "").replace(/<(br|\/p|\/li|\/div)[^>]*>/gi, "$&\n"), "text/html").body.textContent?.trim() ?? "";

function VariantDetail({ v }: { v: Variant }) {
  const china = useChinaSite();
  const images = [...new Set([v.mainImage, ...(v.media ?? []).map((m) => m.url)])].filter((u): u is string => !!u && /^(https?:\/)?\//.test(u));
  const weight = Number(v.weightLb);
  return (
    <Descriptions size="small" column={1} bordered title={v.title}>
      <Descriptions.Item label={t("图片")}>
        {images.length ? <Image.PreviewGroup><Space wrap>{images.map((u) => <Image key={u} src={u} width={88} height={88} style={{ objectFit: "contain" }} alt="" />)}</Space></Image.PreviewGroup> : "—"}
      </Descriptions.Item>
      <Descriptions.Item label={t("卖点")}>{v.bulletPoints?.length ? v.bulletPoints.map((b, i) => <div key={i}>{b}</div>) : "—"}</Descriptions.Item>
      <Descriptions.Item label={t("详情")}><div style={{ whiteSpace: "pre-line" }}>{plainText(v.detailHtml) || "—"}</div></Descriptions.Item>
      <Descriptions.Item label={t("含包装重量")}>{!v.weightLb || !Number.isFinite(weight) ? "—" : china ? t("{{n}} 千克", { n: +(weight * KG_PER_LB).toFixed(3) }) : t("{{n}} 磅", { n: weight })}</Descriptions.Item>
    </Descriptions>
  );
}

/** 展开行：提交内容逐项列出，不再看原始 JSON。 */
function PayloadDetail({ s }: { s: SubmissionItem }) {
  const p = parsePayload(s);
  // 名称取不到（没有权限或已删除）时显示 ID
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories, meta: { silentError: true }, staleTime: 5 * 60_000, enabled: s.type === "NEW_PRODUCT" });
  const brands = useQuery({ queryKey: ["brands"], queryFn: catalogApi.brands, meta: { silentError: true }, enabled: s.type === "NEW_PRODUCT" });
  if (!p) return <Typography.Text type="secondary">{s.payload}</Typography.Text>;
  if (s.type === "EDIT_SUGGESTION") {
    return (
      <Descriptions size="small" column={1} bordered>
        {Object.entries(p).map(([k, v]) => (
          <Descriptions.Item key={k} label={EDIT_FIELDS[k] ?? k}>
            {text(v)}
          </Descriptions.Item>
        ))}
      </Descriptions>
    );
  }
  const variants = (p.variants as Variant[] | undefined) ?? [];
  const categoryId = String(p.categoryId ?? "");
  const brandId = String(p.brandId ?? "");
  return (
    <Space direction="vertical" size={12} style={{ width: "100%" }}>
      <Descriptions size="small" column={3}>
        <Descriptions.Item label={t("款名")}>{(p.familyName as string) ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={t("类目")}>{(categoryNames(categories.data).get(categoryId) ?? categoryId) || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("品牌")}>{(brands.data?.find((b) => b.brandId === brandId)?.name ?? brandId) || "—"}</Descriptions.Item>
      </Descriptions>
      <Table
        size="small"
        rowKey={(_, i) => String(i)}
        pagination={false}
        dataSource={variants}
        columns={[
          { title: t("变体标题"), dataIndex: "title" },
          { title: "GTIN", dataIndex: "gtin", width: 160, render: (v?: string) => v ?? "—" },
          { title: t("型号"), dataIndex: "modelNumber", width: 160, render: (v?: string) => v ?? "—" },
        ]}
      />
      {variants.map((v, i) => <VariantDetail key={i} v={v} />)}
    </Space>
  );
}

function SubmissionsTab() {
  const act = useAct();
  const reject = useReject();
  const qc = useQueryClient();
  const [status, setStatus] = useState("PENDING");
  const list = useQuery({ queryKey: ["review-submissions", status], queryFn: () => reviewApi.submissions(status) });
  const refresh = () => void qc.invalidateQueries({ queryKey: ["review-submissions"] });

  return (
    <>
      <Select
        aria-label={t("提交状态")}
        value={status}
        style={{ width: 200, marginBottom: 16 }}
        onChange={setStatus}
        options={[{ value: "PENDING", label: t("待审核") }, { value: "APPROVED", label: t("已通过") }, { value: "REJECTED", label: t("已驳回") }, { value: "WITHDRAWN", label: t("已撤回") }]}
      />
      <Table<SubmissionItem>
        rowKey="submissionId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={scrollY}
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        expandable={{ expandedRowRender: (s) => <PayloadDetail s={s} /> }}
        columns={[
          { title: t("类型"), width: 100, render: (_, s) => <Tag color={s.type === "NEW_PRODUCT" ? "blue" : undefined}>{s.type === "NEW_PRODUCT" ? t("新产品") : t("修改建议")}</Tag> },
          { title: t("商家"), width: 160, ellipsis: true, render: (_, s) => s.sellerName || s.sellerId || "—" },
          { title: t("内容（展开看明细）"), ellipsis: true, render: (_, s) => payloadSummary(s) },
          {
            title: t("依据"),
            width: 140,
            render: (_, s) =>
              s.evidenceUrls?.length
                ? s.evidenceUrls.map((u, i) => (
                    <div key={u}>
                      <Typography.Link href={u} target="_blank" title={u}>
                        {t("材料 {{n}}", { n: i + 1 })}
                      </Typography.Link>
                    </div>
                  ))
                : "—",
          },
          { title: t("关联商品"), width: 90, align: "right", render: (_, s) => s.offerIds?.length ?? 0 },
          { title: t("提交时间"), width: 150, render: (_, s) => (s.createdAt ? formatSiteTime(s.createdAt) : "—") },
          {
            title: t("状态"),
            width: 90,
            render: (_, s) => <Tag color={SUBMISSION_STATUS[s.status ?? ""]?.color}>{SUBMISSION_STATUS[s.status ?? ""]?.label ?? s.status}</Tag>,
          },
          {
            title: t("操作"),
            width: 140,
            render: (_, s) =>
              s.status === "PENDING" ? (
                <Space size={0}>
                  <Button size="small" type="link" onClick={() => act(() => reviewApi.reviewSubmission(s.submissionId!, true), refresh, t("已通过"))}>{t("通过")}</Button>
                  <Button
                    size="small"
                    type="link"
                    danger
                    onClick={() => reject(t("驳回该提交"), (note) => act(() => reviewApi.reviewSubmission(s.submissionId!, false, note), refresh, t("已驳回")))}
                  >
                    {t("驳回")}</Button>
                </Space>
              ) : (
                s.reviewNote
              ),
          },
        ]}
      />
    </>
  );
}

function ContentTab() {
  const act = useAct();
  const reject = useReject();
  const qc = useQueryClient();
  const list = useQuery({ queryKey: ["review-content"], queryFn: () => reviewApi.offers({ contentReviewStatus: "PENDING" }) });
  const refresh = () => void qc.invalidateQueries({ queryKey: ["review-content"] });

  return (
    <Table<OfferItem>
      rowKey="offerId"
      size="middle"
      sticky={{ offsetHeader: 56 }}
      scroll={scrollY}
      loading={list.isPending}
      dataSource={list.data?.items}
      pagination={false}
      columns={[
        { title: "SKU", dataIndex: "sellerSku", width: 220 },
        { title: t("标题"), dataIndex: "title", ellipsis: true },
        { title: t("状态"), width: 100, render: (_, o) => <Tag color={OFFER_STATUS[o.status!]?.color}>{OFFER_STATUS[o.status!]?.label ?? o.status}</Tag> },
        {
          title: t("操作"),
          width: 140,
          render: (_, o) => (
            <Space size={0}>
              <Button size="small" type="link" onClick={() => act(() => reviewApi.reviewContent(o.offerId!, true), refresh, t("已通过"))}>{t("通过")}</Button>
              <Button size="small" type="link" danger onClick={() => reject(t("驳回商品内容"), (note) => act(() => reviewApi.reviewContent(o.offerId!, false, note), refresh, t("已驳回")))}>
                {t("驳回")}</Button>
            </Space>
          ),
        },
      ]}
    />
  );
}

function BrandAuthTab() {
  const act = useAct();
  const reject = useReject();
  const qc = useQueryClient();
  const [status, setStatus] = useState<string | undefined>("PENDING");
  const list = useQuery({ queryKey: ["review-brand-auth", status], queryFn: () => reviewApi.brandAuths(status) });
  const refresh = () => void qc.invalidateQueries({ queryKey: ["review-brand-auth"] });

  return (
    <>
      <Select
        aria-label={t("授权状态")}
        allowClear
        value={status}
        placeholder={t("全部状态")}
        style={{ width: 200, marginBottom: 16 }}
        onChange={setStatus}
        options={Object.entries(AUTH_STATUS).map(([value, s]) => ({ value, label: s.label }))}
      />
      <Table<BrandAuthItem>
        rowKey="authId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={scrollY}
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        columns={[
          { title: t("品牌"), dataIndex: "brandName" },
          { title: t("类型"), dataIndex: "authType", width: 140, render: (v?: string) => AUTH_TYPE[v ?? ""] ?? v ?? "—" },
          { title: t("有效期至"), width: 140, render: (_, a) => a.validTo ?? t("长期") },
          { title: t("材料"), width: 120, render: (_, a) => a.evidence?.map((u) => <div key={u}><Typography.Link href={u} target="_blank">{t("查看")}</Typography.Link></div>) },
          { title: t("状态"), width: 100, render: (_, a) => <Tag color={AUTH_STATUS[a.status ?? ""]?.color}>{AUTH_STATUS[a.status ?? ""]?.label ?? a.status}</Tag> },
          {
            title: t("操作"),
            width: 140,
            render: (_, a) =>
              a.status === "PENDING" ? (
                <Space size={0}>
                  <Button size="small" type="link" onClick={() => act(() => reviewApi.reviewBrandAuth(a.authId!, true), refresh, t("已通过"))}>{t("通过")}</Button>
                  <Button size="small" type="link" danger onClick={() => reject(t("驳回品牌授权"), (note) => act(() => reviewApi.reviewBrandAuth(a.authId!, false, note), refresh, t("已驳回")))}>
                    {t("驳回")}</Button>
                </Space>
              ) : null,
          },
        ]}
      />
    </>
  );
}

function BanTab() {
  const act = useAct();
  const qc = useQueryClient();
  const [banning, setBanning] = useState<OfferItem>();
  const [reason, setReason] = useState("");
  const [status, setStatus] = useState("ON_SHELF");
  const list = useQuery({ queryKey: ["review-offers", status], queryFn: () => reviewApi.offers({ status }) });
  const refresh = () => void qc.invalidateQueries({ queryKey: ["review-offers"] });

  return (
    <>
      <Select
        aria-label={t("商品状态")}
        value={status}
        style={{ width: 200, marginBottom: 16 }}
        onChange={setStatus}
        options={Object.entries(OFFER_STATUS).map(([value, s]) => ({ value, label: s.label }))}
      />
      <Table<OfferItem>
        rowKey="offerId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={scrollY}
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        columns={[
          { title: "SKU", dataIndex: "sellerSku", width: 220 },
          { title: t("标题"), dataIndex: "title", ellipsis: true },
          { title: t("状态"), width: 100, render: (_, o) => <Tag color={OFFER_STATUS[o.status!]?.color}>{OFFER_STATUS[o.status!]?.label ?? o.status}</Tag> },
          { title: t("封禁原因"), dataIndex: "banReason", ellipsis: true, render: (v?: string) => v || "—" },
          {
            title: t("操作"),
            width: 100,
            render: (_, o) =>
              o.status === "BANNED" ? (
                <Button
                  size="small"
                  type="link"
                  onClick={() =>
                    act(
                      async () => {
                        const r = await reviewApi.unban([o.offerId!]);
                        if (r.failed?.[o.offerId!]) throw new Error(r.failed[o.offerId!]);
                      },
                      refresh,
                      t("已解封"),
                    )
                  }
                >
                  {t("解封")}</Button>
              ) : (
                <Button size="small" type="link" danger onClick={() => setBanning(o)}>{t("封禁")}</Button>
              ),
          },
        ]}
      />
      <Modal
        title={t("封禁：{{value}}", { value: banning?.sellerSku ?? "" })}
        open={!!banning}
        onCancel={() => setBanning(undefined)}
        okButtonProps={{ disabled: !reason.trim() }}
        onOk={() =>
          act(() => reviewApi.ban([banning!.offerId!], reason.trim()), () => {
            setBanning(undefined);
            setReason("");
            refresh();
          }, t("已封禁"))
        }
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">{t("封禁后商品立即下架，商家不能自行上架；解封后回到已下架状态。")}</Typography.Paragraph>
        <Input.TextArea aria-label={t("封禁原因")} value={reason} onChange={(e) => setReason(e.target.value)} placeholder={t("如 IP_NOTICE:CS2611030001 或违规说明")} />
      </Modal>
    </>
  );
}
