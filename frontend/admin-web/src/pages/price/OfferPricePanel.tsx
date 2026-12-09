import { currencySymbol, siteCurrency, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Descriptions, Input, Modal, Popconfirm, Space, Table, Tag } from "antd";
import { Button, Form } from "../../ui/async";
import { MsrpEvidenceUpload } from "./MsrpPanel";
import { useState } from "react";
import { useSearchParams } from "react-router";
import { label } from "../../dict";
import {
  CHANGE_SOURCE_LABEL,
  HIT_LABEL,
  priceReasonText,
  PRICE_TYPE_LABEL,
  STRIKE_LABEL,
  money,
  priceApi,
  time,
  toIso,
  type PriceChangeResult,
  type PriceLineItem,
  type PriceLogItem,
  type PriceType,
} from "./priceApi";
import { t as tr } from "../../i18n";

const STATUS_LABEL: Record<string, string> = { SCHEDULED: tr("已排期"), ACTIVE: tr("生效中"), EXPIRED: tr("已结束") };
const MSRP_LABEL: Record<string, string> = { PENDING: tr("待核验"), VERIFIED: tr("已核验"), REJECTED: tr("已驳回") };

const errorText = errorMessage;

/** 不拦截的设价提示（如低于 $0.50 买家单独购买时无法用卡支付，变更 iteration-5 #782）：文案由后端按请求语言给出。 */
const hintText = (r?: PriceChangeResult) =>
  (r?.items?.[0]?.hints ?? []).map((h) => h.message || h.code).filter(Boolean).join(" ");

/** 按 offer 查看当前价、有效价、划线价与价格行；改价、限时价、MSRP 提交与核验、改价日志、划线价证据。 */
export function OfferPricePanel() {
  const { message } = App.useApp();
  // 站点币种（中国站人民币）：改价与 MSRP 提交的币种、输入框前缀
  const china = useChinaSite();
  const currency = siteCurrency(china);
  const sym = currencySymbol(china);
  const qc = useQueryClient();
  // 从商品列表的“价格”链接进来（/prices?offerId=…）时直接查询该商品（变更 iteration-5 #777）
  const [params] = useSearchParams();
  const initialOfferId = params.get("offerId")?.trim() || undefined;
  const [offerId, setOfferId] = useState<string | undefined>(initialOfferId);
  const [pending, setPending] = useState<PriceChangeResult>();
  const [logPage, setLogPage] = useState(1);
  const [evidenceOpen, setEvidenceOpen] = useState(false);
  const [rejecting, setRejecting] = useState<PriceLineItem>();

  const overview = useQuery({ meta: { silentError: true }, queryKey: ["price-offer", offerId], queryFn: () => priceApi.offer(offerId!), enabled: !!offerId });
  const logs = useQuery({ queryKey: ["price-logs", offerId, logPage], queryFn: () => priceApi.logs(offerId!, logPage), enabled: !!offerId && overview.isSuccess });
  const evidence = useQuery({ queryKey: ["price-evidence", offerId], queryFn: () => priceApi.strikeEvidence(offerId!), enabled: !!offerId && evidenceOpen && overview.isSuccess });

  const refresh = () => {
    qc.invalidateQueries({ queryKey: ["price-offer", offerId] });
    qc.invalidateQueries({ queryKey: ["price-logs", offerId] });
  };

  /** 改价结果：立即生效 / 须二次确认 / 待审批 / 被拦截。 */
  const handleResult = (r: PriceChangeResult) => {
    const item = r.items?.[0];
    switch (item?.status) {
      case "APPLIED":
        message.success(tr("已生效"));
        setPending(undefined);
        break;
      case "NEED_CONFIRM":
        setPending(r);
        break;
      case "PENDING_APPROVAL":
        message.info(tr("触发价格护栏，已提交审批"));
        setPending(undefined);
        break;
      default:
        message.error(tr("价格超出允许范围：{{value}}", { value: (item?.hits ?? []).map((h) => HIT_LABEL[h] ?? h).join("、") }));
    }
    // 设价提示不影响是否生效；待二次确认时在确认条里显示
    const hint = hintText(r);
    if (hint && item?.status !== "NEED_CONFIRM" && item?.status !== "REJECTED") message.warning(hint);
    refresh();
  };

  const change = async (type: PriceType, amount: string, startAt?: string, endAt?: string, reason?: string) => {
    try {
      handleResult(await priceApi.change(offerId!, type, { amount, currency }, startAt, endAt, reason));
    } catch (e) {
      message.error(errorText(e, tr("保存失败")));
    }
  };

  const run = async (work: () => Promise<unknown>, ok: string) => {
    try {
      await work();
      message.success(ok);
      refresh();
    } catch (e) {
      message.error(errorText(e, tr("操作失败")));
    }
  };

  const o = overview.data;
  const eff = o?.effective;

  return (
    <Space orientation="vertical" size="large" style={{ width: "100%" }}>
      <Input.Search
        aria-label={tr("商品 ID")}
        defaultValue={initialOfferId}
        placeholder={tr("输入商品 ID 查询")}
        enterButton={tr("查询")}
        style={{ maxWidth: 360 }}
        onSearch={(v) => {
          setPending(undefined);
          setLogPage(1);
          setEvidenceOpen(false);
          setOfferId(v.trim() || undefined);
        }}
      />
      {overview.isError && <Alert type="error" showIcon message={errorText(overview.error, tr("查询失败"))} />}
      {o && (
        <>
          <Descriptions bordered size="small" column={3} title={tr("商品 {{offerId}}（产品 {{productId}}）", { offerId: o.offerId, productId: o.productId })}>
            <Descriptions.Item label={tr("有效单价")}>{eff ? money(eff.unitPrice) : <Tag color="red">{tr("无有效价")}</Tag>}</Descriptions.Item>
            <Descriptions.Item label={tr("来源")}>{eff ? (eff.source === "SALE" ? tr("限时价") : tr("标准售价")) : "—"}</Descriptions.Item>
            <Descriptions.Item label={tr("标准售价")}>{money(eff?.regularPrice)}</Descriptions.Item>
            <Descriptions.Item label={tr("划线价")}>{money(eff?.strikePrice)}</Descriptions.Item>
            <Descriptions.Item label={tr("划线类型")}>{STRIKE_LABEL[eff?.strikeType ?? "NONE"]}</Descriptions.Item>
            <Descriptions.Item label={tr("价格版本")}>{o.priceVersion}</Descriptions.Item>
            <Descriptions.Item label={tr("限时价结束")}>{time(eff?.saleEndsAt)}</Descriptions.Item>
            <Descriptions.Item label={tr("前期价（Was）")}>
              {money(o.reference?.wasPrice)} {o.reference?.wasEligible ? <Tag color="green">{tr("可展示")}</Tag> : <Tag>{tr("不可展示")}</Tag>}
            </Descriptions.Item>
            <Descriptions.Item label={tr("近 90 天限时价天数")}>{o.reference?.saleDays90 ?? 0}</Descriptions.Item>
          </Descriptions>

          {pending && (
            <Alert
              type="warning"
              showIcon
              message={tr("触发价格护栏：{{value}}，确认后生效", { value: (pending.items?.[0]?.hits ?? []).map((h) => HIT_LABEL[h] ?? h).join("、") })}
              description={hintText(pending) || undefined}
              action={
                <Button
                  type="primary"
                  danger
                  onClick={async () => {
                    try {
                      handleResult(await priceApi.confirm(pending.requestId!));
                    } catch (e) {
                      message.error(errorText(e, tr("确认失败")));
                    }
                  }}
                >
                  {tr("确认改价")}</Button>
              }
            />
          )}

          <Space wrap align="start">
            <Form name="regular" layout="inline" aria-label={tr("改价")} onFinish={(v: { amount: string; startAt?: string; reason?: string }) => change("REGULAR", v.amount, toIso(v.startAt), undefined, v.reason)}>
              <Form.Item label={tr("标准售价")} name="amount" rules={[{ required: true }]}>
                <Input prefix={sym} style={{ width: 120 }} />
              </Form.Item>
              <Form.Item label={tr("生效时间")} name="startAt" tooltip={tr("留空为立即生效")}>
                <Input type="datetime-local" aria-label={tr("生效时间")} />
              </Form.Item>
              <Form.Item label={tr("原因")} name="reason">
                <Input style={{ width: 140 }} />
              </Form.Item>
              <Button type="primary" htmlType="submit">{tr("改价")}</Button>
            </Form>
          </Space>
          <Form name="sale" layout="inline" aria-label={tr("限时价")} onFinish={(v: { amount: string; startAt: string; endAt: string }) => change("SALE", v.amount, toIso(v.startAt), toIso(v.endAt))}>
            <Form.Item label={tr("限时价")} name="amount" rules={[{ required: true }]}>
              <Input prefix={sym} style={{ width: 120 }} />
            </Form.Item>
            <Form.Item label={tr("开始")} name="startAt" rules={[{ required: true }]}>
              <Input type="datetime-local" aria-label={tr("开始")} />
            </Form.Item>
            <Form.Item label={tr("结束")} name="endAt" rules={[{ required: true }]}>
              <Input type="datetime-local" aria-label={tr("结束")} />
            </Form.Item>
            <Button htmlType="submit">{tr("排期限时价")}</Button>
          </Form>
          <Form
            name="msrp"
            layout="inline"
            aria-label="MSRP"
            onFinish={(v: { amount: string; evidenceRef: string }) => run(() => priceApi.submitMsrp(offerId!, { amount: v.amount, currency }, v.evidenceRef), tr("已提交，待核验"))}
          >
            <Form.Item label="MSRP" name="amount" rules={[{ required: true }]}>
              <Input prefix={sym} style={{ width: 120 }} />
            </Form.Item>
            <Form.Item label={tr("依据")} name="evidenceRef" rules={[{ required: true }]} tooltip={tr("厂商价目表、包装印刷与主流零售商在售链接；也可上传 PDF 或图片")}>
              <Input style={{ width: 280 }} placeholder={tr("说明、链接或上传的文件")} />
            </Form.Item>
            <MsrpEvidenceUpload offerId={offerId!} />
            <Button htmlType="submit">{tr("提交 MSRP")}</Button>
          </Form>

          <Table<PriceLineItem>
            rowKey="priceId"
            size="small"
            title={() => tr("价格行")}
            dataSource={o.lines}
            pagination={false}
            columns={[
              { title: tr("类型"), dataIndex: "type", render: (t: string) => PRICE_TYPE_LABEL[t] ?? t },
              { title: tr("金额"), dataIndex: "amount", render: money },
              { title: tr("开始"), dataIndex: "startAt", render: time },
              { title: tr("结束"), dataIndex: "endAt", render: time },
              {
                title: tr("状态"),
                render: (_, r) => (
                  <>
                    {STATUS_LABEL[r.status ?? ""] ?? r.status}
                    {r.msrpVerifyStatus && <Tag style={{ marginLeft: 8 }}>{MSRP_LABEL[r.msrpVerifyStatus] ?? r.msrpVerifyStatus}</Tag>}
                  </>
                ),
              },
              { title: tr("依据"), dataIndex: "evidenceRef" },
              {
                title: tr("操作"),
                render: (_, r) => (
                  <Space>
                    {r.type === "SALE" && r.status !== "EXPIRED" && (
                      <Popconfirm title={tr("取消该限时价？")} onConfirm={() => run(() => priceApi.cancelSale(r.priceId!), tr("已取消"))}>
                        <Button size="small">{tr("取消")}</Button>
                      </Popconfirm>
                    )}
                    {r.type === "MSRP" && r.msrpVerifyStatus === "PENDING" && (
                      <>
                        <Button size="small" type="primary" onClick={() => run(() => priceApi.verifyMsrp(r.priceId!, true), tr("已核验"))}>
                          {tr("核验通过")}</Button>
                        <Button size="small" danger onClick={() => setRejecting(r)}>
                          {tr("驳回")}</Button>
                      </>
                    )}
                  </Space>
                ),
              },
            ]}
          />

          <Table<PriceLogItem>
            rowKey="id"
            size="small"
            title={() => (
              <Space>
                {tr("改价日志")}<Button size="small" onClick={() => setEvidenceOpen(true)}>
                  {tr("划线价证据")}</Button>
              </Space>
            )}
            loading={logs.isPending}
            dataSource={logs.data?.items}
            pagination={{ current: logPage, pageSize: 20, total: logs.data?.total, onChange: setLogPage }}
            columns={[
              { title: tr("版本"), dataIndex: "priceVersion" },
              { title: tr("类型"), dataIndex: "priceType", render: (t: string) => PRICE_TYPE_LABEL[t] ?? t },
              { title: tr("原价"), dataIndex: "oldAmount", render: money },
              { title: tr("新价"), dataIndex: "newAmount", render: money },
              { title: tr("生效时间"), dataIndex: "effectiveAt", render: time },
              { title: tr("来源"), dataIndex: "source", render: (v?: string) => label(CHANGE_SOURCE_LABEL, v) },
              // 后端带出姓名（变更 iteration-5 #793）；0 为系统（定时生效等），账号已不存在时退回 id
              { title: tr("操作人"), dataIndex: "operatorName", render: (v: string | null | undefined, r) => v ?? (r.operatorId === "0" ? tr("系统") : r.operatorId) },
              { title: tr("原因"), dataIndex: "reason", render: (v?: string) => priceReasonText(v) },
            ]}
          />
        </>
      )}

      <Modal title={tr("划线价证据（近 90 天）")} open={evidenceOpen} onCancel={() => setEvidenceOpen(false)} footer={null} width={720}>
        {evidence.data && (
          <>
            <p>
              {tr("当前划线价：")}{money(evidence.data.strikePrice)}（{STRIKE_LABEL[evidence.data.strikeType ?? "NONE"]}）
            </p>
            <Table
              rowKey="bizDate"
              size="small"
              dataSource={evidence.data.daily}
              pagination={false}
              columns={[
                { title: tr("业务日"), dataIndex: "bizDate" },
                { title: tr("时间加权价"), dataIndex: "effectivePrice", render: money },
                { title: tr("标准售价"), dataIndex: "regularPrice", render: money },
                { title: tr("限时价"), dataIndex: "onSale", render: (v: boolean) => (v ? tr("是") : tr("否")) },
                { title: tr("在售有货"), dataIndex: "onShelf", render: (v: boolean) => (v ? tr("是") : tr("否")) },
              ]}
            />
          </>
        )}
      </Modal>

      <Modal title={tr("驳回 MSRP")} open={!!rejecting} onCancel={() => setRejecting(undefined)} footer={null} destroyOnHidden>
        <Form
          name="msrpReject"
          layout="vertical"
          onFinish={async (v: { reason: string }) => {
            await run(() => priceApi.verifyMsrp(rejecting!.priceId!, false, v.reason), tr("已驳回"));
            setRejecting(undefined);
          }}
        >
          <Form.Item label={tr("驳回原因")} name="reason" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Button type="primary" danger htmlType="submit">
            {tr("驳回")}</Button>
        </Form>
      </Modal>
    </Space>
  );
}
