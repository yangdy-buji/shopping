import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { Alert, App, Descriptions, Drawer, Form as AntForm, Input, InputNumber, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { useChinaSite } from "../../site";
import { formatSiteTime } from "../../siteTime";
import { Button, Form, Modal } from "../../ui/async";
import { sellerSettlementApi as api, type SellerTransfer } from "./sellerSettlementApi";

const ACCOUNT_STATUS: Record<string, { label: string; color?: string }> = {
  NONE: { label: t("没有开通") },
  ONBOARDING: { label: t("资料没交齐"), color: "warning" },
  REVIEWING: { label: t("渠道审核中"), color: "processing" },
  ACTIVE: { label: t("可以收款"), color: "success" },
  DISABLED: { label: t("已停用"), color: "error" },
};
const TRANSFER_STATUS: Record<string, { label: string; color?: string }> = {
  PENDING: { label: t("处理中"), color: "processing" },
  DONE: { label: t("已完成"), color: "success" },
  FAILED: { label: t("被拒绝"), color: "error" },
};

/** 渠道拒绝的原因；没有对应说明时显示原因码。 */
export const payoutError = (code?: string) => (code === "INSUFFICIENT_BALANCE" ? t("余额不足") : code);

function RecoverModal({ transfer, onClose }: { transfer: SellerTransfer; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = AntForm.useForm<{ amount: string; reason: string }>();
  // 同一次弹窗重复提交用同一请求号，只撤回一次；被拒绝后换新的
  const [requestNo, setRequestNo] = useState(newIdempotencyKey);
  return (
    <Modal
      open
      title={t("撤回货款")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        try {
          const r = await api.recover(transfer.billNo ?? "", { requestNo, amount: v.amount, reason: v.reason.trim() });
          if (r.status === "FAILED") {
            setRequestNo(newIdempotencyKey());
            message.error(t("渠道拒绝了撤回：{{reason}}", { reason: payoutError(r.failCode) }));
            return;
          }
          message.success(r.status === "DONE" ? t("已撤回") : t("渠道还没有确认，系统会自动核对"));
          onClose();
        } catch (e) {
          message.error(errorMessage(e, t("操作失败")));
        } finally {
          await qc.invalidateQueries({ queryKey: ["seller-settlement"] });
        }
      }}
    >
      <Typography.Paragraph>{t("从商家的 Stripe 余额里撤回，用来抵扣他欠平台的款。商家余额不足时会失败。提交后立即执行。")}</Typography.Paragraph>
      <Form form={form} layout="vertical">
        <Form.Item name="amount" label={t("金额")} rules={[{ required: true }]}>
          <InputNumber stringMode min="0.01" max={transfer.amount?.amount} precision={2} style={{ width: "100%" }} />
        </Form.Item>
        <Form.Item name="reason" label={t("理由")} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea maxLength={255} rows={3} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** 商家的渠道收款账户，以及转给商家、撤回的记录（iteration-5 #1068）。 */
export function SellerPayoutDrawer({ sellerId, name, canWrite, onClose }: { sellerId: string; name: string; canWrite: boolean; onClose: () => void }) {
  const [recovering, setRecovering] = useState<SellerTransfer>();
  const q = useQuery({ queryKey: ["seller-settlement", "payout", sellerId], queryFn: () => api.payout(sellerId, true) });
  const p = q.data;
  const china = useChinaSite();
  const status = ACCOUNT_STATUS[p?.status ?? ""];
  return (
    <Drawer open width={960} title={t("收款账户 · {{seller}}", { seller: name })} onClose={onClose}>
      {p && !p.available && <Alert type="info" showIcon title={t("本站点不能在线转账，请线下付款后登记。")} style={{ marginBottom: 16 }} />}
      {p?.available && (
        <Descriptions column={1} style={{ marginBottom: 16 }}>
          <Descriptions.Item label={t("状态")}>
            <Space>
              <Tag color={status?.color}>{status?.label ?? p.status}</Tag>
              {p.status === "NONE" && t("商家在商家后台的“货款与账单”里开通")}
            </Space>
          </Descriptions.Item>
          {p.channelAccountId && <Descriptions.Item label={china ? t("微信支付二级商户号") : t("Stripe 账户号")}>{p.channelAccountId}</Descriptions.Item>}
          {(p.requirements?.length ?? 0) > 0 && <Descriptions.Item label={china ? t("微信支付的说明") : t("还缺的资料")}>{p.requirements?.join("、")}</Descriptions.Item>}
        </Descriptions>
      )}
      <Table<SellerTransfer>
        rowKey="transferNo"
        size="small"
        loading={q.isPending}
        dataSource={p?.transfers}
        pagination={false}
        scroll={{ x: "max-content" }}
        columns={[
          { title: t("时间"), dataIndex: "createdAt", render: (v?: string) => (v ? formatSiteTime(v) : "—") },
          { title: t("类型"), dataIndex: "kind", render: (v: string) => (v === "REVERSAL" ? t("撤回") : t("转给商家")) },
          { title: t("结算单"), dataIndex: "billNo" },
          { title: t("金额"), render: (_, r) => `${r.amount?.amount} ${r.amount?.currency}` },
          {
            title: t("状态"),
            render: (_, r) => (
              <Space>
                <Tag color={TRANSFER_STATUS[r.status ?? ""]?.color}>{TRANSFER_STATUS[r.status ?? ""]?.label ?? r.status}</Tag>
                {payoutError(r.failCode)}
              </Space>
            ),
          },
          { title: t("渠道单号"), dataIndex: "channelId", render: (v?: string) => v ?? "—" },
          {
            title: t("操作"),
            render: (_, r) =>
              canWrite && !china && r.kind === "TRANSFER" && r.status === "DONE" ? (
                <Button size="small" danger onClick={() => setRecovering(r)}>
                  {t("撤回货款")}
                </Button>
              ) : null,
          },
        ]}
      />
      {recovering && <RecoverModal transfer={recovering} onClose={() => setRecovering(undefined)} />}
    </Drawer>
  );
}
