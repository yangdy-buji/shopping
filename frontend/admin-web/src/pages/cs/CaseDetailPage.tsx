import { siteCurrency, useChinaSite } from "../../site";
import { newIdempotencyKey, randomUuid } from "@yuanyuan/api-client";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Card, Col, Descriptions, Empty, Form, Input, Radio, Row, Select, Space, Table, Tag, Timeline } from "antd";
import { Button, Modal } from "../../ui/async";
import { useState } from "react";
import { useParams } from "react-router";
import {
  CASE_ACTOR,
  CASE_CHANNEL,
  CASE_EVENT,
  CASE_STATUS,
  CASE_TYPE,
  REQUESTER_TYPE,
  COMP_STATUS,
  MANUAL_RESOLUTION_CODES,
  RESOLUTION_CODES,
  csApi,
  errorText,
  money,
  time,
  type CaseDetail,
  type CaseItem,
  type CompensationItem,
  type Sidebar,
} from "./csApi";
import { ComplaintPanel, NoticePanel } from "./ComplaintPanels";
import { t } from "../../i18n";

const VISIBILITY: Record<string, string> = { INTERNAL: t("内部"), REQUESTER: t("买家可见"), SELLER: t("商家可见"), ALL: t("公开") };

/**
 * 工单详情（管理后台 #24）：左侧时间线、回复 / 内部备注、可执行动作（按后端 actions 展示，判定与执行同一套）与赔付记录；
 * 右侧侧栏为订单、物流、售后与赔付摘要（后端聚合并脱敏，每次查看记审计）。
 */
export function CaseDetailPage() {
  const { caseNo = "" } = useParams();
  const qc = useQueryClient();
  const { message } = App.useApp();
  const detail = useQuery({ meta: { silentError: true }, queryKey: ["cs-case", caseNo], queryFn: () => csApi.detail(caseNo) });
  const [modal, setModal] = useState<"resolve" | "compensate" | "transfer" | "link">();
  const refresh = () => qc.invalidateQueries({ queryKey: ["cs-case", caseNo] });
  const run = async (action: () => Promise<unknown>, ok: string) => {
    try {
      await action();
      message.success(ok);
      await refresh();
    } catch (e) {
      message.error(errorText(e, t("操作失败")));
    }
  };
  if (detail.isPending) return <Card loading />;
  if (!detail.data) return <Card>{errorText(detail.error, t("工单不存在"))}</Card>;
  const d = detail.data;
  const can = (a: string) => d.actions?.includes(a) ?? false;
  const s = d.summary ?? ({} as CaseItem);
  return (
    <Row gutter={16}>
      <Col span={15}>
        <Card
          title={t("工单 {{caseNo}}", { caseNo: s.caseNo })}
          extra={
            <Space wrap>
              {can("ASSIGN") && <Button onClick={() => run(() => csApi.assign(caseNo), t("已认领"))}>{t("认领")}</Button>}
              {can("WAIT_REQUESTER") && (
                <Button onClick={() => run(() => csApi.status(caseNo, "WAIT_REQUESTER"), t("已置为等待买家"))}>{t("等待买家")}</Button>
              )}
              {can("WAIT_INTERNAL") && (
                <Button onClick={() => run(() => csApi.status(caseNo, "WAIT_INTERNAL"), t("已置为等待内部"))}>{t("等待内部")}</Button>
              )}
              {can("TRANSFER") && <Button onClick={() => setModal("transfer")}>{t("转派")}</Button>}
              {can("LINK_ORDER") && <Button onClick={() => setModal("link")}>{t("关联订单")}</Button>}
              {can("COMPENSATE") && <Button onClick={() => setModal("compensate")}>{t("发起赔付")}</Button>}
              {can("RESOLVE") && (
                <Button type="primary" onClick={() => setModal("resolve")}>
                  {t("结案")}</Button>
              )}
              {can("REOPEN") && <Button onClick={() => run(() => csApi.reopen(caseNo), t("已重开"))}>{t("重开")}</Button>}
              {can("CLOSE") && <Button danger onClick={() => run(() => csApi.status(caseNo, "CLOSED"), t("已关闭"))}>{t("关闭")}</Button>}
            </Space>
          }
        >
          <Descriptions size="small" column={2} bordered>
            <Descriptions.Item label={t("类型")}>{CASE_TYPE[s.type ?? ""] ?? s.type}</Descriptions.Item>
            <Descriptions.Item label={t("状态")}>
              <Tag color={CASE_STATUS[s.status ?? ""]?.color}>{CASE_STATUS[s.status ?? ""]?.label ?? s.status}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label={t("主题")}>{s.subject}</Descriptions.Item>
            <Descriptions.Item label={t("渠道 / 优先级")}>
              {CASE_CHANNEL[s.channel ?? ""] ?? s.channel} / {s.priority}
            </Descriptions.Item>
            <Descriptions.Item label={t("请求方")}>
              {REQUESTER_TYPE[d.requesterType ?? ""] ?? d.requesterType} {d.requesterId !== "0" ? d.requesterId : ""}
              {(d.requesterType === "GUEST" || d.requesterType === "RIGHTS_HOLDER") && <GuestContact caseNo={s.caseNo ?? ""} />}
              {d.requesterType === "GUEST" && <GuestReply caseNo={s.caseNo ?? ""} />}
            </Descriptions.Item>
            <Descriptions.Item label={t("处理人")}>{s.assigneeId ?? t("未分派")}</Descriptions.Item>
            <Descriptions.Item label={t("订单 / 售后")}>
              {s.orderNo ?? "—"} / {s.aftersaleNo ?? "—"}
            </Descriptions.Item>
            <Descriptions.Item label={t("解决截止")}>{time(s.slaResolveAt)}</Descriptions.Item>
            {d.resolutionCode && (
              <Descriptions.Item label={t("结案")} span={2}>
                {RESOLUTION_CODES[d.resolutionCode] ?? d.resolutionCode} {d.resolutionSummary ?? ""}
              </Descriptions.Item>
            )}
            {(d.externalConversations?.length ?? 0) > 0 && (
              <Descriptions.Item label={t("外部会话")} span={2}>
                {d.externalConversations?.join("，")}
              </Descriptions.Item>
            )}
          </Descriptions>
          <ComplaintPanel detail={d} onDone={refresh} />
          <NoticePanel detail={d} onDone={refresh} />
          <h4 style={{ marginTop: 16 }}>{t("时间线")}</h4>
          <Timeline
            items={(d.timeline ?? []).map((e) => ({
              color: e.visibleTo === "INTERNAL" ? "gray" : "blue",
              children: (
                <div>
                  <b>{CASE_EVENT[e.eventType ?? ""] ?? e.eventType}</b> · {CASE_ACTOR[e.actorType ?? ""] ?? e.actorType}
                  {e.actorId ? ` ${e.actorId}` : ""} · {VISIBILITY[e.visibleTo ?? ""] ?? e.visibleTo} · {time(e.at)}
                  {e.content && <div style={{ whiteSpace: "pre-wrap" }}>{e.content}</div>}
                </div>
              ),
            }))}
          />
          {(can("REPLY") || can("NOTE")) && <NoteForm caseNo={caseNo} canReply={can("REPLY")} onDone={refresh} />}
          <h4 style={{ marginTop: 16 }}>{t("赔付")}</h4>
          <CompensationTable items={d.compensations ?? []} />
        </Card>
      </Col>
      <Col span={9}>
        <SidebarPanel sidebar={d.sidebar} />
      </Col>
      {modal === "resolve" && <ResolveModal caseNo={caseNo} onClose={() => setModal(undefined)} onDone={refresh} />}
      {modal === "transfer" && <TransferModal caseNo={caseNo} onClose={() => setModal(undefined)} onDone={refresh} />}
      {modal === "link" && <LinkModal caseNo={caseNo} onClose={() => setModal(undefined)} onDone={refresh} />}
      {modal === "compensate" && <CompensateModal detail={d} onClose={() => setModal(undefined)} onDone={refresh} />}
    </Row>
  );
}

function NoteForm({ caseNo, canReply, onDone }: { caseNo: string; canReply: boolean; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ content: string; visibleTo: string }>();
  const [saving, setSaving] = useState(false);
  return (
    <Form
      form={form}
      layout="vertical"
      initialValues={{ visibleTo: "INTERNAL" }}
      onFinish={async (v) => {
        setSaving(true);
        try {
          await csApi.note(caseNo, v.content, v.visibleTo);
          message.success(v.visibleTo === "INTERNAL" ? t("备注已保存") : t("回复已发送"));
          form.resetFields();
          onDone();
        } catch (e) {
          message.error(errorText(e, t("发送失败")));
        } finally {
          setSaving(false);
        }
      }}
    >
      <Form.Item name="visibleTo">
        <Radio.Group>
          <Radio value="INTERNAL">{t("内部备注")}</Radio>
          {canReply && <Radio value="REQUESTER">{t("回复买家（邮件提醒）")}</Radio>}
        </Radio.Group>
      </Form.Item>
      <Form.Item name="content" rules={[{ required: true, message: t("请输入内容") }]}>
        <Input.TextArea rows={3} aria-label={t("内容")} maxLength={2000} />
      </Form.Item>
      <Button htmlType="submit" type="primary" loading={saving}>
        {t("提交")}</Button>
    </Form>
  );
}

export function CompensationTable({ items }: { items: CompensationItem[] }) {
  if (!items.length) return <Empty description={t("暂无赔付")} image={Empty.PRESENTED_IMAGE_SIMPLE} />;
  return (
    <Table<CompensationItem>
      size="small"
      rowKey="compensationNo"
      pagination={false}
      dataSource={items}
      columns={[
        { title: t("赔付单"), dataIndex: "compensationNo" },
        { title: t("金额"), dataIndex: "amount", render: money },
        { title: t("方式"), dataIndex: "payoutMethod", render: (v: string) => (v === "COUPON" ? t("赔付券") : t("人工打款")) },
        { title: t("级别"), dataIndex: "approvalLevel" },
        {
          title: t("状态"),
          dataIndex: "status",
          render: (v: string) => <Tag color={COMP_STATUS[v]?.color}>{COMP_STATUS[v]?.label ?? v}</Tag>,
        },
      ]}
    />
  );
}

export function SidebarPanel({ sidebar }: { sidebar?: Sidebar }) {
  if (!sidebar) return <Card title={t("侧栏")}>{t("无数据")}</Card>;
  return (
    <Card title={t("侧栏（脱敏）")} size="small">
      {(sidebar.unavailable?.length ?? 0) > 0 && (
        <p style={{ color: "#d46b08" }}>{t("暂不可用：")}{sidebar.unavailable?.join("、")}</p>
      )}
      <Descriptions size="small" column={1}>
        <Descriptions.Item label={t("买家")}>
          {sidebar.buyerId ?? t("未识别")} {sidebar.buyerEmailMasked ?? ""}
        </Descriptions.Item>
      </Descriptions>
      <h4>{t("订单")}</h4>
      {(sidebar.orders ?? []).length === 0 && <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t("无订单")} />}
      {(sidebar.orders ?? []).map((o) => (
        <Card key={o.orderNo} size="small" style={{ marginBottom: 8 }} title={`${o.orderNo} · ${o.statusText ?? o.status ?? ""}`}>
          <div>{t("实付")}{" "}{money(o.payAmount)} {" "}{t("· 下单")}{" "}{time(o.createdAt)}</div>
          <div>
            {t("收货人")}{" "}{o.receiverNameMasked ?? "—"} {o.receiverPhoneMasked ?? ""} · {o.receiverState ?? ""} {o.receiverZip3 ?? ""}
          </div>
          <div>{(o.itemTitles ?? []).join("；")}</div>
          {(o.packages ?? []).map((p) => (
            <div key={p.packageNo}>
              {t("包裹")}{" "}{p.packageNo}：{p.carrierCode ?? ""} {p.trackingNo ?? ""} · {p.latestEvent ?? p.status ?? ""}
              {p.deliveredAt ? t(" · 签收 {{time}} {{value}}", { time: time(p.deliveredAt), value: p.deliveredZip3 ?? "" }) : ""}
            </div>
          ))}
        </Card>
      ))}
      <h4>{t("售后")}</h4>
      {(sidebar.aftersales ?? []).length === 0 && <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t("无售后")} />}
      {(sidebar.aftersales ?? []).map((a) => (
        <div key={a.aftersaleNo}>
          {a.aftersaleNo} · {a.type} · {a.status} {" "}{t("· 申请")}{" "}{money(a.applyAmount)} {" "}{t("· 已退")}{" "}{money(a.refundTotal)}
        </div>
      ))}
      <h4>{t("赔付记录")}</h4>
      <CompensationTable items={sidebar.compensations ?? []} />
    </Card>
  );
}

function ResolveModal({ caseNo, onClose, onDone }: { caseNo: string; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ resolutionCode: string; summary?: string }>();
  return (
    <Modal
      open
      title={t("结案")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        try {
          await csApi.resolve(caseNo, v.resolutionCode, v.summary);
          message.success(t("已结案"));
          onDone();
          onClose();
        } catch (e) {
          message.error(errorText(e, t("结案失败")));
        }
      }}
    >
      <Form form={form} layout="vertical" initialValues={{ resolutionCode: "ANSWERED" }}>
        <Form.Item name="resolutionCode" label={t("结案原因")} rules={[{ required: true }]}>
          <Select aria-label={t("结案原因")} options={Object.entries(MANUAL_RESOLUTION_CODES).map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        <Form.Item name="summary" label={t("摘要（买家可见）")}>
          <Input.TextArea aria-label={t("摘要")} maxLength={500} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function TransferModal({ caseNo, onClose, onDone }: { caseNo: string; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ targetQueue: string; reason?: string }>();
  return (
    <Modal
      open
      title={t("转派")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        try {
          await csApi.transfer(caseNo, v.targetQueue, v.reason);
          message.success(t("已转派"));
          onDone();
          onClose();
        } catch (e) {
          message.error(errorText(e, t("转派失败")));
        }
      }}
    >
      <Form form={form} layout="vertical" initialValues={{ targetQueue: "GENERAL" }}>
        <Form.Item name="targetQueue" label={t("目标队列")} rules={[{ required: true }]}>
          <Select
            aria-label={t("目标队列")}
            options={[
              { value: "GENERAL", label: t("咨询") },
              { value: "AFTERSALE_REVIEW", label: t("售后升级与核实") },
              { value: "COMPLAINT", label: t("投诉") },
            ]}
          />
        </Form.Item>
        <Form.Item name="reason" label={t("原因")}>
          <Input aria-label={t("原因")} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function LinkModal({ caseNo, onClose, onDone }: { caseNo: string; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ orderNo?: string; aftersaleNo?: string }>();
  return (
    <Modal
      open
      title={t("关联订单 / 售后单")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        try {
          await csApi.link(caseNo, v.orderNo || undefined, v.aftersaleNo || undefined);
          message.success(t("已关联"));
          onDone();
          onClose();
        } catch (e) {
          message.error(errorText(e, t("关联失败")));
        }
      }}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="orderNo" label={t("子单号")}>
          <Input aria-label={t("子单号")} />
        </Form.Item>
        <Form.Item name="aftersaleNo" label={t("售后单号")}>
          <Input aria-label={t("售后单号")} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** 安抚赔付：金额按阈值自动通过（≤ $20）或进入审批；默认平台承担、赔付券。requestId 由前端生成作为幂等键。 */
export function CompensateModal({ detail, onClose, onDone }: { detail: CaseDetail; onClose: () => void; onDone: () => void }) {
  const currency = siteCurrency(useChinaSite());
  const { message } = App.useApp();
  const [form] = Form.useForm<{ amount: string; payoutMethod: string; reason: string }>();
  const [requestId] = useState(() => randomUuid());
  return (
    <Modal
      open
      title={t("发起安抚赔付")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        try {
          const r = await csApi.createCompensation({
            requestId,
            caseNo: detail.summary?.caseNo,
            type: "GOODWILL",
            bearer: "PLATFORM",
            amount: { amount: v.amount, currency },
            payoutMethod: v.payoutMethod,
            reason: v.reason,
          });
          message.success(t("已创建赔付单 {{value}}", { value: r.no ?? "" }));
          onDone();
          onClose();
        } catch (e) {
          message.error(errorText(e, t("创建失败")));
        }
      }}
    >
      <Form form={form} layout="vertical" initialValues={{ payoutMethod: "COUPON" }}>
        <Form.Item
          name="amount"
          label={t("金额（USD）")}
          rules={[{ required: true, pattern: /^\d{1,7}(\.\d{1,2})?$/, message: t("请输入金额，最多 2 位小数") }]}
        >
          <Input aria-label={t("金额")} />
        </Form.Item>
        <Form.Item name="payoutMethod" label={t("发放方式")}>
          <Radio.Group>
            <Radio value="COUPON">{t("赔付券（无门槛，365 天）")}</Radio>
            <Radio value="MANUAL_PAYOUT">{t("人工打款")}</Radio>
          </Radio.Group>
        </Form.Item>
        <Form.Item name="reason" label={t("原因")} rules={[{ required: true, message: t("请填写原因") }]}>
          <Input.TextArea aria-label={t("原因")} maxLength={500} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

const DELIVERY: Record<string, string> = {
  SENT: t("已发送"),
  PENDING: t("渠道暂时不可用，系统会自动重试"),
  FAILED: t("发送失败（地址被拒），请改用其他方式联系"),
  SUPPRESSED: t("对方地址在退信名单中，未发送"),
};

/** 系统内回复游客（变更 iteration-5 #551）：邮件发到工单的联系邮箱，坐席不需要也看不到地址；回复进时间线（对请求方可见）。 */
export function GuestReply({ caseNo }: { caseNo: string }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const [content, setContent] = useState("");
  // 同一次编辑用同一个请求号：双击或网络重试不会重复发信
  const [requestId, setRequestId] = useState(() => newIdempotencyKey());
  const send = () =>
    csApi.replyGuest(caseNo, requestId, content.trim()).then(
      (r) => {
        const s = r.deliveryStatus ?? "";
        if (s === "SENT" || s === "PENDING") message.success(DELIVERY[s]);
        else message.warning(DELIVERY[s] ?? s);
        setOpen(false);
        setContent("");
        setRequestId(newIdempotencyKey());
        qc.invalidateQueries();
      },
      (e) => void message.error(errorText(e, t("发送失败"))),
    );
  return (
    <>
      <Button size="small" style={{ marginLeft: 8 }} onClick={() => setOpen(true)}>
        {t("回复游客")}</Button>
      <Modal title={t("回复游客（邮件）")} open={open} onCancel={() => setOpen(false)} okText={t("发送")} onOk={send} okButtonProps={{ disabled: !content.trim() }}>
        <Input.TextArea aria-label={t("回复内容")} rows={6} maxLength={2000} value={content} onChange={(e) => setContent(e.target.value)} />
      </Modal>
    </>
  );
}

/** 游客工单的联系方式：默认不显示，填写理由后查看（记审计）；回复请用“回复游客”（一期收尾 A5，设计变更 iteration-4 #304、iteration-5 #551）。 */
export function GuestContact({ caseNo }: { caseNo: string }) {
  const { message } = App.useApp();
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState("");
  const [contact, setContact] = useState<{ email?: string; name?: string; phone?: string; address?: string } | null>(null);
  const reveal = () =>
    csApi.revealContact(caseNo, reason).then(
      (c) => {
        setContact(c);
        setOpen(false);
      },
      (e) => void message.error(errorText(e, t("查看失败"))),
    );
  if (contact) {
    return (
      <span style={{ marginLeft: 8 }} data-testid="guest-contact">
        {contact.name ? `${contact.name} · ` : ""}
        {contact.email ?? t("（无邮箱）")}
        {contact.phone ? ` · ${contact.phone}` : ""}
        {contact.address ? ` · ${contact.address}` : ""}
      </span>
    );
  }
  return (
    <>
      <Button size="small" style={{ marginLeft: 8 }} onClick={() => setOpen(true)}>
        {t("查看联系方式")}</Button>
      <Modal title={t("查看联系方式（记审计）")} open={open} onCancel={() => setOpen(false)} okText={t("查看")} onOk={reveal} okButtonProps={{ disabled: !reason.trim() }}>
        <Input.TextArea aria-label={t("查看理由")} rows={2} maxLength={255} value={reason} onChange={(e) => setReason(e.target.value)} />
      </Modal>
    </>
  );
}
