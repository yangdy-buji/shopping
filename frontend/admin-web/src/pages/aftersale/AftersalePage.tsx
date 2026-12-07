import { siteCurrency, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  App,
  Button,
  Card,
  Checkbox,
  Descriptions,
  Drawer,
  Form,
  Input,
  InputNumber,
  Modal,
  Select,
  Space,
  Switch,
  Table,
  Tabs,
  Tag,
  Timeline,
} from "antd";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { tradeAdminApi, type OrderDetail } from "../../api";
import {
  AFS_ACTION,
  AFS_ACTOR,
  AFS_REASON,
  AFS_REFUND_STATUS,
  AFS_STATUS,
  AFS_TYPE,
  GIFT_HANDLING,
  GIFT_RESULT,
  INSPECT_RESULTS,
  ITEM_TYPE,
  LABEL_ISSUE,
  RETURN_METHOD,
  RISK_FLAG,
  SYSTEM_TRIGGER,
  TRACK_EXCEPTION,
  label,
  QUEUES,
  AFS_DEFAULT_REASON,
  AFS_REASON_TYPES,
  aftersaleAdminApi,
  fmt,
  orderShipped,
  type AfsDetail,
  type AfsPreview,
  type AfsSummary,
  type ItemAmountInput,
} from "./aftersaleApi";
import { ForceRefundReviews } from "./ForceRefundReviews";

const INSPECT_LABELS: Record<string, string> = Object.fromEntries(INSPECT_RESULTS);
import { t } from "../../i18n";

/** 强制退款复核页签（迭代 4 #123）：只对有 aftersale:force_refund 的员工显示。 */
const FORCE_REVIEW_TAB = "FORCE_REFUND_REVIEW";

/**
 * 售后处理（异常队列，管理后台 #11）：政策内的退货与退款由系统自动批准，本页只处理例外——政策外与未收到货待审核、到仓验收（成色分级、
 * 按行调低金额、残次不回补可售）、补发、拦截失败与退款失败；审核前看退款试算（按件上限、行可退余额、运费余额、拆分）；代客创建与强制退款、
 * 卖家主动退款（缺货）。可执行动作原样来自后端 AftersaleActionPolicy。
 */
export function AftersalePage() {
  const [queue, setQueue] = useState("POLICY_REVIEW");
  const [keyword, setKeyword] = useState<string>();
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState<string>();
  const [create, setCreate] = useState<"onBehalf" | "sellerRefund">();
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canForce = perms.has("*") || perms.has("aftersale:force_refund");
  const reviewing = queue === FORCE_REVIEW_TAB;
  const list = useQuery({
    queryKey: ["aftersales", queue, keyword, page],
    queryFn: () => aftersaleAdminApi.list(queue, keyword, page),
    enabled: !reviewing,
  });
  const tabs: [string, string][] = canForce ? [...QUEUES, [FORCE_REVIEW_TAB, t("强制退款复核")]] : QUEUES;
  return (
    <Card
      title={t("售后处理")}
      extra={
        <Space>
          <Button onClick={() => setCreate("onBehalf")}>{t("代客创建")}</Button>
          <Button onClick={() => setCreate("sellerRefund")}>{t("缺货退款")}</Button>
        </Space>
      }
    >
      <Tabs
        activeKey={queue}
        onChange={(k) => {
          setPage(1);
          setQueue(k);
        }}
        items={tabs.map(([key, label]) => ({ key, label }))}
      />
      {reviewing ? <ForceRefundReviews /> : null}
      <Input.Search
        hidden={reviewing}
        aria-label={t("售后单号或订单号")}
        placeholder={t("售后单号 / 订单号")}
        allowClear
        style={{ maxWidth: 320, marginBottom: 12 }}
        onSearch={(v) => {
          setPage(1);
          setKeyword(v || undefined);
        }}
      />
      <Table<AfsSummary>
        style={reviewing ? { display: "none" } : undefined}
        rowKey="aftersaleNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          { title: t("售后单号"), dataIndex: "aftersaleNo", render: (v: string) => <Button type="link" onClick={() => setOpen(v)}>{v}</Button> },
          { title: t("订单号"), dataIndex: "orderNo" },
          { title: t("类型"), dataIndex: "type", render: (v: string) => AFS_TYPE[v] ?? v },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (v: string, r) => (
              <Space size={4}>
                <Tag color={AFS_STATUS[v]?.color}>{AFS_STATUS[v]?.label ?? v}</Tag>
                {r.refundStatus === "FAILED" || r.refundStatus === "OFFLINE_PENDING" ? <Tag color="red">{t("退款失败")}</Tag> : null}
                {r.riskFlag ? <Tag color="volcano">{label(RISK_FLAG, r.riskFlag)}</Tag> : null}
              </Space>
            ),
          },
          { title: t("原因"), dataIndex: "reasonCode", render: (v?: string) => label(AFS_REASON, v) },
          { title: t("商品"), dataIndex: "firstItemTitle" },
          { title: t("申请金额"), dataIndex: "applyAmount", render: fmt },
          { title: t("节点截止"), dataIndex: "nodeDeadlineAt", render: (v: string) => (v ? new Date(v).toLocaleString("zh-CN") : "—") },
        ]}
      />
      {open && <AftersaleDrawer aftersaleNo={open} onClose={() => setOpen(undefined)} />}
      {create && <CreateModal mode={create} onClose={() => setCreate(undefined)} />}
    </Card>
  );
}

function AftersaleDrawer({ aftersaleNo, onClose }: { aftersaleNo: string; onClose: () => void }) {
  const { message } = App.useApp();
  const currency = siteCurrency(useChinaSite());
  const qc = useQueryClient();
  const detail = useQuery({ queryKey: ["aftersale", aftersaleNo], queryFn: () => aftersaleAdminApi.detail(aftersaleNo) });
  const [panel, setPanel] = useState<"approve" | "reject" | "negotiate" | "inspect" | "redo">();
  const staff = useStaffSession();
  const staffPerms = new Set(staff.data?.permissions ?? []);
  // 接口要 aftersale:handle 或 risk:manage（仓库只有 aftersale:inspect，变更 iteration-5 #322）
  const canSeeRisk = staffPerms.has("*") || staffPerms.has("aftersale:handle") || staffPerms.has("risk:manage");
  const d = detail.data;
  const actions = new Set(d?.actions ?? []);

  const done = async (p: Promise<unknown>, ok: string) => {
    try {
      await p;
      message.success(ok);
      setPanel(undefined);
      await qc.invalidateQueries({ queryKey: ["aftersale", aftersaleNo] });
      await qc.invalidateQueries({ queryKey: ["aftersales"] });
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  return (
    <Drawer title={t("售后单 {{aftersaleNo}}", { aftersaleNo })} open onClose={onClose} size="large" destroyOnHidden>
      {d && (
        <Space direction="vertical" style={{ width: "100%" }}>
          <Descriptions column={2} size="small" bordered>
            <Descriptions.Item label={t("状态")}>
              <Tag color={AFS_STATUS[d.summary?.status ?? ""]?.color}>{AFS_STATUS[d.summary?.status ?? ""]?.label}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label={t("类型")}>{AFS_TYPE[d.summary?.type ?? ""]}</Descriptions.Item>
            <Descriptions.Item label={t("订单号")}>{d.summary?.orderNo}</Descriptions.Item>
            <Descriptions.Item label={t("原因")}>
              {label(AFS_REASON, d.summary?.reasonCode)}（{d.responsibility === "BUYER" ? t("买家责任") : t("卖家责任")}）
            </Descriptions.Item>
            <Descriptions.Item label={t("发起")}>
              {label(AFS_ACTOR, d.summary?.initiator)}
              {d.systemTrigger ? ` · ${label(SYSTEM_TRIGGER, d.systemTrigger)}` : ""}
            </Descriptions.Item>
            <Descriptions.Item label={t("政策内")}>{d.summary?.policyIn ? t("是") : t("否")}</Descriptions.Item>
            <Descriptions.Item label={t("退款总额")}>{fmt(d.summary?.refundTotal)}</Descriptions.Item>
            <Descriptions.Item label={t("退款状态")}>{label(AFS_REFUND_STATUS, d.summary?.refundStatus)}</Descriptions.Item>
            <Descriptions.Item label={t("退运费")}>{fmt(d.refundFreight)}</Descriptions.Item>
            <Descriptions.Item label={t("面单费（扣）")}>{fmt(d.returnLabelFee)}</Descriptions.Item>
            <Descriptions.Item label={t("赠品扣减")}>{fmt(d.giftDeduction)}</Descriptions.Item>
            <Descriptions.Item label={t("卖家承担运费")}>{fmt(d.sellerBorneFreight)}</Descriptions.Item>
            {d.caseNo && <Descriptions.Item label={t("客服工单")}>{d.caseNo}</Descriptions.Item>}
            {d.summary?.riskFlag && <Descriptions.Item label={t("风控标记")}>{label(RISK_FLAG, d.summary.riskFlag)}</Descriptions.Item>}
            {d.description && <Descriptions.Item label={t("说明")} span={2}>{d.description}</Descriptions.Item>}
          </Descriptions>
          <Table
            rowKey="itemId"
            size="small"
            pagination={false}
            dataSource={d.items}
            columns={[
              { title: t("商品"), dataIndex: "title" },
              { title: t("类型"), dataIndex: "itemType", render: (v?: string) => label(ITEM_TYPE, v) },
              { title: t("件数"), dataIndex: "quantity" },
              { title: t("按件上限"), dataIndex: "maxRefundable", render: fmt },
              { title: t("申请"), dataIndex: "applyAmount", render: fmt },
              { title: t("同意"), dataIndex: "approvedAmount", render: fmt },
              { title: t("验收调整"), dataIndex: "inspectedAmount", render: fmt },
            ]}
          />
          {(d.gifts ?? []).length > 0 && (
            <Table
              rowKey="giftItemId"
              size="small"
              pagination={false}
              dataSource={d.gifts}
              columns={[
                { title: t("赠品"), dataIndex: "title" },
                { title: t("处理"), dataIndex: "handling", render: (v?: string) => label(GIFT_HANDLING, v) },
                { title: t("结果"), dataIndex: "result", render: (v?: string) => label(GIFT_RESULT, v) },
                { title: t("不退回扣减"), dataIndex: "deductValue", render: fmt },
              ]}
            />
          )}
          {d.returnShipment && (
            <Descriptions column={2} size="small" title={t("退货物流与验收")}>
              <Descriptions.Item label={t("方式")}>{label(RETURN_METHOD, d.returnShipment.method)}</Descriptions.Item>
              <Descriptions.Item label={t("运单")}>{`${d.returnShipment.carrierCode ?? ""} ${d.returnShipment.trackingNo ?? ""}`}</Descriptions.Item>
              <Descriptions.Item label={t("签收")}>{d.returnShipment.signedAt ? new Date(d.returnShipment.signedAt).toLocaleString("zh-CN") : "—"}</Descriptions.Item>
              <Descriptions.Item label={t("验收")}>{label(INSPECT_LABELS, d.returnShipment.inspectResult)}</Descriptions.Item>
              {/* 面单失败（RETRYING / FAILED）与退货包裹轨迹异常（EXCEPTION / RETURN_TO_SENDER），变更 iteration-5 #711、#713 */}
              {d.returnShipment.labelIssue && <Descriptions.Item label={t("面单问题")}>{label(LABEL_ISSUE, d.returnShipment.labelIssue)}</Descriptions.Item>}
              {d.returnShipment.trackException && <Descriptions.Item label={t("轨迹异常")}>{label(TRACK_EXCEPTION, d.returnShipment.trackException)}</Descriptions.Item>}
            </Descriptions>
          )}
          {canSeeRisk && <BuyerRisk detail={d} />}
          <Space wrap>
            {actions.has("APPROVE") && <Button type="primary" onClick={() => setPanel("approve")}>{t("同意")}</Button>}
            {actions.has("REJECT") && <Button danger onClick={() => setPanel("reject")}>{t("拒绝")}</Button>}
            {actions.has("INSPECT") && <Button type="primary" onClick={() => setPanel("inspect")}>{t("验收")}</Button>}
            {actions.has("NEGOTIATE") && <Button onClick={() => setPanel("negotiate")}>{t("留言 / 协商")}</Button>}
            {actions.has("REDO_SERVICE") && <Button onClick={() => setPanel("redo")}>{t("安排返工")}</Button>}
            {actions.has("RETRY_REFUND") && (
              <Button onClick={() => done(aftersaleAdminApi.retryRefund(aftersaleNo), t("已重新发起退款"))}>{t("重试退款")}</Button>
            )}
          </Space>
          {panel === "approve" && <ApprovePanel detail={d} onSubmit={(p) => done(p, t("已同意"))} />}
          {panel === "redo" && <ReasonPanel label={t("返工说明")} onSubmit={(v) => done(aftersaleAdminApi.redoService(aftersaleNo, v), t("已安排返工"))} />}
          {panel === "reject" && <ReasonPanel label={t("拒绝理由")} onSubmit={(v) => done(aftersaleAdminApi.reject(aftersaleNo, v), t("已拒绝"))} />}
          {panel === "negotiate" && <NegotiatePanel onSubmit={(m, internal, amount) => done(aftersaleAdminApi.negotiate(aftersaleNo, m, internal, amount, currency), t("已发送"))} />}
          {panel === "inspect" && <InspectPanel detail={d} onSubmit={(p) => done(p, t("已验收"))} />}
          <Card size="small" title={t("时间线")}>
            <Timeline
              items={(d.timeline ?? []).map((l) => ({
                children: (
                  <>
                    {`${l.at ? new Date(l.at).toLocaleString("zh-CN") : ""} ${label(AFS_ACTOR, l.actorType)} ${label(AFS_ACTION, l.action)}${l.content ? ` · ${l.content}` : ""}${
                      l.proposedAmount ? ` · ${fmt(l.proposedAmount)}` : ""
                    }`}
                    <EvidenceLinks urls={l.evidenceUrls} />
                  </>
                ),
              }))}
            />
          </Card>
        </Space>
      )}
    </Drawer>
  );
}

/**
 * 售后凭证：私有对象的短时签名链接（10 分钟内有效，迭代 4 #121），新标签页打开；过期后重新打开详情即重新签发。
 * 用链接而不是内嵌图片：签名地址在对象存储域名下，不必放宽后台 CSP 的 img-src / media-src。
 */
function EvidenceLinks({ urls }: { urls?: string[] | null }) {
  if (!urls?.length) return null;
  return (
    <Space size={4} wrap style={{ marginLeft: 8 }}>
      {urls.map((u, i) => (
        <a key={u} href={u} target="_blank" rel="noopener noreferrer">
          {t("凭证")}{" "}{i + 1}
        </a>
      ))}
    </Space>
  );
}

/** 审核：按行同意金额与追加退运费，提交前试算四层上限与拆分。 */
function ApprovePanel({ detail, onSubmit }: { detail: AfsDetail; onSubmit: (p: Promise<unknown>) => void }) {
  const currency = siteCurrency(useChinaSite());
  const no = detail.summary?.aftersaleNo ?? "";
  const goods = (detail.items ?? []).filter((i) => i.itemType !== "GIFT");
  const [amounts, setAmounts] = useState<Record<string, string>>(
    Object.fromEntries(goods.map((i) => [i.itemId ?? "", i.applyAmount?.amount ?? "0.00"])),
  );
  const [freight, setFreight] = useState<string>();
  const [returnMethod, setReturnMethod] = useState<string>("PREPAID_LABEL");
  const [withReturn, setWithReturn] = useState(false);
  const [preview, setPreview] = useState<AfsPreview>();
  const items: ItemAmountInput[] = Object.entries(amounts).map(([itemId, amount]) => ({ itemId, amount }));
  const isReturn = detail.summary?.type === "RETURN_REFUND";
  const isReship = detail.summary?.type === "RESHIP";
  return (
    <Card size="small" title={t("同意")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        {!isReship &&
          goods.map((i) => (
            <Space key={i.itemId}>
              <span>{i.title}</span>
              <InputNumber
                aria-label={t("同意金额 {{title}}", { title: i.title })}
                min={0}
                step={0.01}
                value={Number(amounts[i.itemId ?? ""])}
                onChange={(v) => setAmounts((prev) => ({ ...prev, [i.itemId ?? ""]: Number(v ?? 0).toFixed(2) }))}
              />
            </Space>
          ))}
        {!isReship && (
          <Space>
            <span>{t("追加退运费")}</span>
            <InputNumber aria-label={t("追加退运费")} min={0} step={0.01} onChange={(v) => setFreight(v ? Number(v).toFixed(2) : undefined)} />
          </Space>
        )}
        {isReturn && (
          <Select
            aria-label={t("退货方式")}
            value={returnMethod}
            onChange={setReturnMethod}
            style={{ width: 200 }}
            options={[
              { value: "PREPAID_LABEL", label: t("预付面单") },
              { value: "QR_CODE", label: t("二维码") },
              { value: "BUYER_SELF", label: t("买家自寄") },
              { value: "RETURNLESS", label: t("免退货") },
            ]}
          />
        )}
        {isReship && (
          <Checkbox checked={withReturn} onChange={(e) => setWithReturn(e.target.checked)}>
            {t("须寄回原件")}</Checkbox>
        )}
        {preview && (
          <Descriptions column={2} size="small" bordered title={preview.valid ? t("试算通过") : t("试算超限")}>
            {(preview.lines ?? []).map((l) => (
              <Descriptions.Item key={l.itemId} label={t("行 {{itemId}}", { itemId: l.itemId })}>
                {t("上限")}{" "}{fmt(l.maxByQuantity)} {" "}{t("/ 余额")}{" "}{fmt(l.lineBalance)} {l.violation ? `· ${l.violation}` : ""}
              </Descriptions.Item>
            ))}
            <Descriptions.Item label={t("运费余额")}>{fmt(preview.freightBalance)}</Descriptions.Item>
            <Descriptions.Item label={t("退款总额")}>{fmt(preview.refundTotal)}</Descriptions.Item>
          </Descriptions>
        )}
        <Space>
          {!isReship && <Button onClick={async () => setPreview(await aftersaleAdminApi.preview(no, items, freight, currency))}>{t("试算")}</Button>}
          <Button
            type="primary"
            onClick={() =>
              onSubmit(
                aftersaleAdminApi.approve(no, {
                  items: isReship ? [] : items,
                  freight,
                  returnMethod: isReturn ? returnMethod : undefined,
                  reshipWithReturn: withReturn,
                  currency,
                }),
              )
            }
          >
            {t("确认同意")}</Button>
        </Space>
      </Space>
    </Card>
  );
}

function ReasonPanel({ label, onSubmit }: { label: string; onSubmit: (v: string) => void }) {
  const [v, setV] = useState("");
  return (
    <Card size="small" title={label}>
      <Space.Compact style={{ width: "100%" }}>
        <Input aria-label={label} value={v} onChange={(e) => setV(e.target.value)} />
        <Button type="primary" disabled={!v.trim()} onClick={() => onSubmit(v)}>
          {t("提交")}</Button>
      </Space.Compact>
    </Card>
  );
}

function NegotiatePanel({ onSubmit }: { onSubmit: (m: string, internal: boolean, amount?: string) => void }) {
  const [m, setM] = useState("");
  const [internal, setInternal] = useState(false);
  const [amount, setAmount] = useState<string>();
  return (
    <Card size="small" title={t("留言 / 协商")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Input.TextArea aria-label={t("留言内容")} value={m} onChange={(e) => setM(e.target.value)} />
        <Space>
          <span>{t("提议金额")}</span>
          <InputNumber aria-label={t("提议金额")} min={0} step={0.01} onChange={(v) => setAmount(v ? Number(v).toFixed(2) : undefined)} />
          <Switch aria-label={t("仅内部可见")} checked={internal} onChange={setInternal} /> {" "}{t("仅内部可见")}</Space>
        <Button type="primary" disabled={!m.trim()} onClick={() => onSubmit(m, internal, amount)}>
          {t("发送")}</Button>
      </Space>
    </Card>
  );
}

/** 验收：成色分级、可二次销售的行（其余计残次）、按行调低金额、赠品是否退回。 */
function InspectPanel({ detail, onSubmit }: { detail: AfsDetail; onSubmit: (p: Promise<unknown>) => void }) {
  const currency = siteCurrency(useChinaSite());
  const no = detail.summary?.aftersaleNo ?? "";
  const goods = (detail.items ?? []).filter((i) => i.itemType !== "GIFT");
  const [result, setResult] = useState("RESELLABLE");
  const [remark, setRemark] = useState("");
  const [restock, setRestock] = useState<string[]>(goods.map((i) => i.itemId ?? ""));
  const [lowered, setLowered] = useState<Record<string, string>>({});
  const [gifts, setGifts] = useState<Record<string, boolean>>(
    Object.fromEntries((detail.gifts ?? []).map((g) => [g.giftItemId ?? "", g.handling === "RETURN"])),
  );
  return (
    <Card size="small" title={t("验收")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Select aria-label={t("验收结果")} value={result} onChange={setResult} style={{ width: 220 }} options={INSPECT_RESULTS.map(([value, label]) => ({ value, label }))} />
        <Checkbox.Group
          value={restock}
          onChange={(v) => setRestock(v as string[])}
          options={goods.map((i) => ({ value: i.itemId ?? "", label: t("回补可售：{{title}}", { title: i.title }) }))}
        />
        {goods.map((i) => (
          <Space key={i.itemId}>
            <span>{t("调低金额")}{" "}{i.title}</span>
            <InputNumber
              aria-label={t("调低金额 {{title}}", { title: i.title })}
              min={0}
              step={0.01}
              onChange={(v) => setLowered((prev) => ({ ...prev, [i.itemId ?? ""]: v === null ? "" : Number(v).toFixed(2) }))}
            />
          </Space>
        ))}
        {(detail.gifts ?? []).map((g) => (
          <Checkbox
            key={g.giftItemId}
            checked={gifts[g.giftItemId ?? ""]}
            onChange={(e) => setGifts((prev) => ({ ...prev, [g.giftItemId ?? ""]: e.target.checked }))}
          >
            {t("赠品已退回：")}{g.title}
          </Checkbox>
        ))}
        <Input aria-label={t("验收说明")} placeholder={t("说明（调低金额须写明原因）")} value={remark} onChange={(e) => setRemark(e.target.value)} />
        <Button
          type="primary"
          onClick={() =>
            onSubmit(
              aftersaleAdminApi.inspect(no, {
                result,
                remark: remark || undefined,
                restockItemIds: result === "MISMATCH" ? [] : restock,
                giftReturned: gifts,
                currency,
                lowered: Object.entries(lowered)
                  .filter(([, v]) => v)
                  .map(([itemId, amount]) => ({ itemId, amount })),
              }),
            )
          }
        >
          {t("提交验收")}</Button>
      </Space>
    </Card>
  );
}

/** 买家退款风险与滥用名单（客服可解除，记审计）。 */
function BuyerRisk({ detail }: { detail: AfsDetail }) {
  const { message } = App.useApp();
  const [buyerId, setBuyerId] = useState("");
  const risk = useQuery({
    queryKey: ["refund-risk", buyerId],
    queryFn: () => aftersaleAdminApi.refundRisk(buyerId),
    enabled: buyerId.length > 0,
  });
  return (
    <Card size="small" title={t("买家退款风险")}>
      <Space wrap>
        <Input.Search aria-label={t("买家 ID")} placeholder={t("买家 ID")} style={{ width: 220 }} onSearch={setBuyerId} />
        {risk.data && (
          <>
            <Tag color={risk.data.abuseListed ? "red" : "green"}>{risk.data.abuseListed ? t("滥用名单") : t("正常")}</Tag>
            <span>
              {t("等级")}{" "}{risk.data.level} {" "}{t("· 90 天未收到货")}{" "}{risk.data.inrCount90d} {" "}{t("次 · 退款率")}{" "}{risk.data.refundRate}
            </span>
            {risk.data.abuseListed && (
              <Button
                onClick={async () => {
                  try {
                    await aftersaleAdminApi.setRefundAbuse(buyerId, "CLEARED", `cleared on ${detail.summary?.aftersaleNo}`);
                    message.success(t("已解除"));
                    await risk.refetch();
                  } catch (e) {
                    message.error(errorMessage(e, t("操作失败")));
                  }
                }}
              >
                {t("解除名单")}</Button>
            )}
          </>
        )}
      </Space>
    </Card>
  );
}

/**
 * 代客创建（客服按买家诉求；强制退款跳过审核）与卖家主动退款（缺货、无法发货）。
 * 输入子单号后加载订单商品行，逐行填本次件数（不超过下单件数），不再手填内部 itemId（变更 iteration-5 #770）。
 */
function CreateModal({ mode, onClose }: { mode: "onBehalf" | "sellerRefund"; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm();
  const [order, setOrder] = useState<OrderDetail>();
  const [loading, setLoading] = useState(false);
  const [qty, setQty] = useState<Record<string, number>>({});
  const load = async () => {
    const orderNo = String(form.getFieldValue("orderNo") ?? "").trim();
    if (!orderNo) return;
    setLoading(true);
    try {
      const o = await tradeAdminApi.order(orderNo);
      setOrder(o);
      setQty({});
      if (mode === "onBehalf") {
        // 按订单是否已发货预选类型与适用的原因（走查 FC-2，变更 5-#795）
        const type = orderShipped(o.status) ? "REFUND_ONLY_SHIPPED" : "REFUND_ONLY_UNSHIPPED";
        form.setFieldsValue({ type, reasonCode: AFS_DEFAULT_REASON[type] });
      }
    } catch (e) {
      setOrder(undefined);
      message.error(errorMessage(e, t("订单加载失败")));
    } finally {
      setLoading(false);
    }
  };
  const type = Form.useWatch("type", form) as string | undefined;
  // 已加载订单时：未发货只能仅退款（未发货），已发货不能选它；原因只列适用于所选类型的（缺货退款固定为未发货类）
  const shipped = order ? orderShipped(order.status) : undefined;
  const typeOptions = Object.entries(AFS_TYPE)
    .filter(([value]) => shipped === undefined || (value === "REFUND_ONLY_UNSHIPPED") !== shipped)
    .map(([value, label]) => ({ value, label }));
  const reasonType = mode === "onBehalf" ? type : "REFUND_ONLY_UNSHIPPED";
  const reasonOptions = Object.entries(AFS_REASON)
    .filter(([value]) => !reasonType || AFS_REASON_TYPES[value]?.includes(reasonType))
    .map(([value, text]) => ({ value, label: text }));
  const submit = async () => {
    const v = await form.validateFields();
    if (!order || order.orderNo !== String(v.orderNo).trim()) {
      message.error(t("请先加载该子单的商品"));
      return;
    }
    const items = Object.entries(qty)
      .filter(([, n]) => n > 0)
      .map(([itemId, n]) => ({ itemId, quantity: String(n) }));
    if (items.length === 0) {
      message.error(t("请至少为一个商品填写件数"));
      return;
    }
    try {
      const orderNo = order.orderNo ?? "";
      const r =
        mode === "onBehalf"
          ? await aftersaleAdminApi.onBehalf({
              orderNo,
              type: v.type,
              items,
              reasonCode: v.reasonCode,
              description: v.description,
              caseNo: v.caseNo,
              force: !!v.force,
            })
          : await aftersaleAdminApi.sellerRefund({ orderNo, items, reasonCode: v.reasonCode ?? "OUT_OF_STOCK", description: v.description });
      if (r.reviewStatus === "PENDING") {
        // 同一订单强制退款累计超过复核阈值：只登记待复核，另一名有强制退款权限的员工通过后才执行（迭代 4 #123）
        message.info(t("金额超过复核阈值，已提交复核 {{value}}，需另一名有强制退款权限的员工复核", { value: r.reviewNo ?? "" }));
        await qc.invalidateQueries({ queryKey: ["force-refund-reviews"] });
      } else {
        message.success(t("已创建 {{aftersaleNo}}", { aftersaleNo: r.aftersaleNo }));
      }
      await qc.invalidateQueries({ queryKey: ["aftersales"] });
      onClose();
    } catch (e) {
      message.error(errorMessage(e, t("创建失败")));
    }
  };
  return (
    <Modal open width={720} title={mode === "onBehalf" ? t("代客创建售后") : t("缺货退款")} onCancel={onClose} onOk={submit} okText={t("创建")}>
      <Form form={form} layout="vertical" initialValues={{ type: "REFUND_ONLY_SHIPPED", reasonCode: mode === "onBehalf" ? "OTHER" : "OUT_OF_STOCK" }}>
        <Form.Item label={t("子单号")} required>
          <Space.Compact style={{ width: "100%" }}>
            <Form.Item name="orderNo" noStyle rules={[{ required: true, whitespace: true }]}>
              <Input aria-label={t("子单号")} onPressEnter={load} />
            </Form.Item>
            <Button onClick={load} loading={loading}>
              {t("加载商品")}</Button>
          </Space.Compact>
        </Form.Item>
        {order && (
          <Table
            size="small"
            rowKey={(l) => l.itemId ?? ""}
            pagination={false}
            style={{ marginBottom: 16 }}
            dataSource={order.lines ?? []}
            columns={[
              { title: t("商品"), render: (_: unknown, l) => [l.title, (l.saleAttrs ?? []).join(" / ")].filter(Boolean).join(" · ") },
              { title: t("下单件数"), dataIndex: "quantity" },
              { title: t("实付"), render: (_: unknown, l) => fmt(l.payAmount) },
              {
                title: t("本次件数"),
                render: (_: unknown, l) => (
                  <InputNumber
                    aria-label={t("本次件数 {{title}}", { title: l.title ?? "" })}
                    min={0}
                    max={Number(l.quantity ?? 0)}
                    precision={0}
                    value={qty[l.itemId ?? ""] ?? 0}
                    onChange={(n) => setQty((q) => ({ ...q, [l.itemId ?? ""]: Number(n ?? 0) }))}
                  />
                ),
              },
            ]}
          />
        )}
        {mode === "onBehalf" && (
          <Form.Item name="type" label={t("类型")}>
            <Select
              aria-label={t("类型")}
              options={typeOptions}
              onChange={(type: string) => {
                const reason = form.getFieldValue("reasonCode") as string | undefined;
                if (!reason || !AFS_REASON_TYPES[reason]?.includes(type)) form.setFieldsValue({ reasonCode: AFS_DEFAULT_REASON[type] });
              }}
            />
          </Form.Item>
        )}
        <Form.Item name="reasonCode" label={t("原因")}>
          <Select aria-label={t("原因")} showSearch optionFilterProp="label" options={reasonOptions} />
        </Form.Item>
        <Form.Item name="description" label={t("说明")}>
          <Input aria-label={t("说明")} />
        </Form.Item>
        {mode === "onBehalf" && (
          <>
            <Form.Item name="caseNo" label={t("客服工单号")}>
              <Input aria-label={t("客服工单号")} />
            </Form.Item>
            <Form.Item name="force" label={t("强制退款（需 aftersale:force_refund）")} valuePropName="checked">
              <Switch aria-label={t("强制退款")} />
            </Form.Item>
          </>
        )}
      </Form>
    </Modal>
  );
}
