import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Input, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { reviewApi, type BrandAuthItem, type OfferItem, type SubmissionItem } from "../../api";
import { OFFER_STATUS } from "./OffersPage";

function useAct() {
  const { message } = App.useApp();
  return async (f: () => Promise<unknown>, done: () => void, ok = "已处理") => {
    try {
      await f();
      message.success(ok);
      done();
    } catch (e) {
      message.error(e instanceof ApiError ? e.message : "操作失败");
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
      content: <Input.TextArea aria-label="驳回原因" onChange={(e) => (note = e.target.value)} />,
      onOk: () => onOk(note),
    });
  };
}

/** 商品审核（管理后台 #18）：新产品与修改建议、商品内容审核、品牌授权审核、封禁与解封。 */
export function ReviewPage() {
  return (
    <Card title="商品审核">
      <Tabs
        items={[
          { key: "submissions", label: "产品提交", children: <SubmissionsTab /> },
          { key: "content", label: "商品内容", children: <ContentTab /> },
          { key: "brand", label: "品牌授权", children: <BrandAuthTab /> },
          { key: "ban", label: "封禁管理", children: <BanTab /> },
        ]}
      />
    </Card>
  );
}

function payloadSummary(s: SubmissionItem) {
  try {
    const p = JSON.parse(s.payload ?? "{}");
    if (s.type === "EDIT_SUGGESTION") return Object.entries(p).map(([k, v]) => `${k} → ${typeof v === "string" ? v : JSON.stringify(v)}`).join("；");
    const first = p.variants?.[0] ?? {};
    return `${p.familyName ?? ""}：${first.title ?? ""}${first.gtin ? `（GTIN ${first.gtin}）` : ""}`;
  } catch {
    return s.payload;
  }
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
        aria-label="提交状态"
        value={status}
        style={{ width: 160, marginBottom: 12 }}
        onChange={setStatus}
        options={[{ value: "PENDING", label: "待审核" }, { value: "APPROVED", label: "已通过" }, { value: "REJECTED", label: "已驳回" }, { value: "WITHDRAWN", label: "已撤回" }]}
      />
      <Table<SubmissionItem>
        rowKey="submissionId"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        columns={[
          { title: "类型", render: (_, s) => <Tag>{s.type === "NEW_PRODUCT" ? "新产品" : "修改建议"}</Tag> },
          { title: "内容", render: (_, s) => payloadSummary(s) },
          { title: "依据", render: (_, s) => s.evidenceUrls?.map((u) => <div key={u}><Typography.Link href={u} target="_blank">{u}</Typography.Link></div>) },
          { title: "关联商品", render: (_, s) => s.offerIds?.length ?? 0 },
          { title: "提交时间", render: (_, s) => s.createdAt?.slice(0, 16).replace("T", " ") },
          {
            title: "操作",
            render: (_, s) =>
              s.status === "PENDING" ? (
                <Space>
                  <Button size="small" type="primary" onClick={() => act(() => reviewApi.reviewSubmission(s.submissionId!, true), refresh, "已通过")}>通过</Button>
                  <Button
                    size="small"
                    danger
                    onClick={() => reject("驳回该提交", (note) => act(() => reviewApi.reviewSubmission(s.submissionId!, false, note), refresh, "已驳回"))}
                  >
                    驳回
                  </Button>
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
      loading={list.isPending}
      dataSource={list.data?.items}
      pagination={false}
      columns={[
        { title: "SKU", dataIndex: "sellerSku" },
        { title: "标题", dataIndex: "title" },
        { title: "状态", render: (_, o) => OFFER_STATUS[o.status!]?.label },
        {
          title: "操作",
          render: (_, o) => (
            <Space>
              <Button size="small" type="primary" onClick={() => act(() => reviewApi.reviewContent(o.offerId!, true), refresh, "已通过")}>通过</Button>
              <Button size="small" danger onClick={() => reject("驳回商品内容", (note) => act(() => reviewApi.reviewContent(o.offerId!, false, note), refresh, "已驳回"))}>
                驳回
              </Button>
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
        aria-label="授权状态"
        allowClear
        value={status}
        style={{ width: 160, marginBottom: 12 }}
        onChange={setStatus}
        options={["PENDING", "ACTIVE", "EXPIRED", "REVOKED"].map((v) => ({ value: v, label: v }))}
      />
      <Table<BrandAuthItem>
        rowKey="authId"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        columns={[
          { title: "品牌", dataIndex: "brandName" },
          { title: "类型", dataIndex: "authType" },
          { title: "有效期至", render: (_, a) => a.validTo ?? "长期" },
          { title: "材料", render: (_, a) => a.evidence?.map((u) => <div key={u}><Typography.Link href={u} target="_blank">查看</Typography.Link></div>) },
          { title: "状态", render: (_, a) => <Tag color={a.status === "ACTIVE" ? "green" : a.status === "PENDING" ? "orange" : undefined}>{a.status}</Tag> },
          {
            title: "操作",
            render: (_, a) =>
              a.status === "PENDING" ? (
                <Space>
                  <Button size="small" type="primary" onClick={() => act(() => reviewApi.reviewBrandAuth(a.authId!, true), refresh, "已通过")}>通过</Button>
                  <Button size="small" danger onClick={() => reject("驳回品牌授权", (note) => act(() => reviewApi.reviewBrandAuth(a.authId!, false, note), refresh, "已驳回"))}>
                    驳回
                  </Button>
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
        aria-label="商品状态"
        value={status}
        style={{ width: 160, marginBottom: 12 }}
        onChange={setStatus}
        options={Object.entries(OFFER_STATUS).map(([value, s]) => ({ value, label: s.label }))}
      />
      <Table<OfferItem>
        rowKey="offerId"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        columns={[
          { title: "SKU", dataIndex: "sellerSku" },
          { title: "标题", dataIndex: "title" },
          { title: "封禁原因", dataIndex: "banReason" },
          {
            title: "操作",
            render: (_, o) =>
              o.status === "BANNED" ? (
                <Button
                  size="small"
                  onClick={() =>
                    act(
                      async () => {
                        const r = await reviewApi.unban([o.offerId!]);
                        if (r.failed?.[o.offerId!]) throw new Error(r.failed[o.offerId!]);
                      },
                      refresh,
                      "已解封",
                    )
                  }
                >
                  解封
                </Button>
              ) : (
                <Button size="small" danger onClick={() => setBanning(o)}>封禁</Button>
              ),
          },
        ]}
      />
      <Modal
        title={`封禁：${banning?.sellerSku ?? ""}`}
        open={!!banning}
        onCancel={() => setBanning(undefined)}
        okButtonProps={{ disabled: !reason.trim() }}
        onOk={() =>
          act(() => reviewApi.ban([banning!.offerId!], reason.trim()), () => {
            setBanning(undefined);
            setReason("");
            refresh();
          }, "已封禁")
        }
        destroyOnHidden
      >
        <Input.TextArea aria-label="封禁原因" value={reason} onChange={(e) => setReason(e.target.value)} placeholder="如 IP_NOTICE:CS2611030001 或违规说明" />
      </Modal>
    </>
  );
}
