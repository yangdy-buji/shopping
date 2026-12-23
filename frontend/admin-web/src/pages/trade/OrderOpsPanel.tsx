import { moneyText, siteCurrency, useChinaSite } from "../../site";
import { useQueryClient } from "@tanstack/react-query";
import { errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { Alert, App, Descriptions, Form, Input, InputNumber, Modal, Space, Tooltip } from "antd";
import { Button } from "../../ui/async";
import { useRef, useState } from "react";
import { tradeAdminApi, type AddressChangePreview, type OrderDetail, type ReceiverInput } from "../../api";
import { useStaffSession } from "../../session";
import { t } from "../../i18n";

/** 运营动作 → 按钮文案（判定来自后端 OrderActionPolicy，接口层不另写一套）。 */
export const OPS_ACTIONS: Record<string, string> = {
  FORCE_CLOSE: t("强制关单"),
  CANCEL_BY_OPS: t("代取消"),
  MODIFY_ADDRESS: t("代改地址"),
  COMPLETE_BY_OPS: t("代为完成"),
  POSTPONE_COMPLETION: t("延后完成"),
};

/** 改地址不可改原因（后台文案）。 */
export const ADDRESS_REASONS: Record<string, string> = {
  OUTBOUND: t("已有包裹出库，平台不可改，引导承运商改派"),
  LIMIT_REACHED: t("已达本单改地址次数上限（上限见系统配置 trade.address-change.max）"),
  FEE_INCREASED: t("改地址会使费用增加，一期不补款，可免费取消后重新下单"),
  UNDELIVERABLE: t("新地址不可达（配送限制、PO Box、APO/FPO 等）"),
  AFTERSALE_IN_PROGRESS: t("已有取消请求或进行中的售后"),
  NOT_MODIFIABLE: t("当前状态不可改地址"),
};

type Pending = { code: string } | null;

/**
 * 订单详情的运营操作（管理后台 #10 迭代 3；权限 trade:order:operate）：按详情 actions 展示可用按钮，不可用的显示原因；
 * 每个操作必须填写原因（写审计）。代改地址先试算（是否可改、应退差额），再带地址版本确认。
 */
export function OrderOpsPanel({ detail }: { detail: OrderDetail }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canOperate = perms.has("*") || perms.has("trade:order:operate");
  const [pending, setPending] = useState<Pending>(null);
  // 代改地址的表单与校验只支持美国地址，中国站提交必失败，先不显示（变更 iteration-5 #1048）
  const chinaSite = useChinaSite();
  const actions = (detail.actions ?? []).filter((a) => a.code && OPS_ACTIONS[a.code] && !(chinaSite && a.code === "MODIFY_ADDRESS"));
  if (!canOperate || actions.length === 0) return null;
  const orderNo = detail.orderNo ?? "";
  const done = async (text: string) => {
    message.success(text);
    setPending(null);
    await qc.invalidateQueries({ queryKey: ["admin-order", orderNo] });
    await qc.invalidateQueries({ queryKey: ["admin-order-logs", orderNo] });
  };
  return (
    <Space wrap aria-label={t("运营操作")}>
      {actions.map((a) => (
        <Tooltip key={a.code} title={a.enabled ? undefined : a.reason}>
          <Button disabled={!a.enabled} onClick={() => setPending({ code: a.code ?? "" })}>
            {OPS_ACTIONS[a.code ?? ""]}
          </Button>
        </Tooltip>
      ))}
      {pending && pending.code !== "MODIFY_ADDRESS" && (
        <ReasonModal
          code={pending.code}
          onCancel={() => setPending(null)}
          onSubmit={async (reason, days) => {
            try {
              if (pending.code === "FORCE_CLOSE") await tradeAdminApi.forceClose(orderNo, reason);
              if (pending.code === "CANCEL_BY_OPS") await tradeAdminApi.cancelByOps(orderNo, reason);
              if (pending.code === "COMPLETE_BY_OPS") await tradeAdminApi.complete(orderNo, reason);
              if (pending.code === "POSTPONE_COMPLETION") await tradeAdminApi.postpone(orderNo, days ?? 3, reason);
              await done(t("{{value}}成功", { value: OPS_ACTIONS[pending.code] }));
            } catch (e) {
              message.error(errorMessage(e, t("操作失败")));
            }
          }}
        />
      )}
      {pending?.code === "MODIFY_ADDRESS" && (
        <AddressModal
          parentOrderNo={detail.parentOrderNo ?? ""}
          onCancel={() => setPending(null)}
          onDone={(refund) => done(refund && refund !== "0.00" ? t("地址已修改，差额 ${{refund}} 原路退回", { refund }) : t("地址已修改"))}
        />
      )}
    </Space>
  );
}

function ReasonModal({
  code,
  onCancel,
  onSubmit,
}: {
  code: string;
  onCancel: () => void;
  onSubmit: (reason: string, days?: number) => Promise<void>;
}) {
  const [form] = Form.useForm<{ reason: string; days?: number }>();
  const [busy, setBusy] = useState(false);
  return (
    <Modal
      open
      title={OPS_ACTIONS[code]}
      okText={t("确认")}
      cancelText={t("取消")}
      confirmLoading={busy}
      onCancel={onCancel}
      onOk={async () => {
        let v: { reason: string; days?: number };
        try {
          v = await form.validateFields();
        } catch {
          return; // 校验提示已显示在表单上
        }
        setBusy(true);
        try {
          await onSubmit(v.reason, v.days);
        } finally {
          setBusy(false);
        }
      }}
    >
      <Form form={form} layout="vertical" initialValues={{ days: 3 }}>
        {code === "POSTPONE_COMPLETION" && (
          <Form.Item name="days" label={t("延后天数")} rules={[{ required: true }]}>
            <InputNumber min={1} max={30} aria-label={t("延后天数")} />
          </Form.Item>
        )}
        <Form.Item name="reason" label={t("原因")} rules={[{ required: true, message: t("请填写原因") }]}>
          <Input.TextArea aria-label={t("原因")} rows={3} maxLength={200} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function AddressModal({
  parentOrderNo,
  onCancel,
  onDone,
}: {
  parentOrderNo: string;
  onCancel: () => void;
  onDone: (refund?: string) => Promise<void>;
}) {
  const { message } = App.useApp();
  const currency = siteCurrency(useChinaSite());
  const [form] = Form.useForm<ReceiverInput & { reason: string }>();
  const [preview, setPreview] = useState<AddressChangePreview>();
  const [busy, setBusy] = useState(false);
  const key = useRef(newIdempotencyKey());
  const receiver = (): ReceiverInput => {
    const v = form.getFieldsValue();
    return { name: v.name, phone: v.phone, line1: v.line1, line2: v.line2, city: v.city, state: v.state, zip: v.zip };
  };
  const check = async () => {
    try {
      await form.validateFields(["name", "line1", "city", "state", "zip"]);
    } catch {
      return;
    }
    try {
      setPreview(await tradeAdminApi.previewAddressChange(parentOrderNo, receiver()));
    } catch (e) {
      message.error(errorMessage(e, t("试算失败")));
    }
  };
  const submit = async () => {
    let v: { reason: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    if (!preview?.modifiable) return;
    setBusy(true);
    try {
      const r = await tradeAdminApi.changeAddress(parentOrderNo, receiver(), preview.addressVersion ?? 1, v.reason, key.current);
      await onDone(r.refundAmount?.amount);
    } catch (e) {
      key.current = newIdempotencyKey();
      message.error(errorMessage(e, t("修改失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open
      title={t("代改地址")}
      okText={t("确认修改")}
      cancelText={t("取消")}
      okButtonProps={{ disabled: !preview?.modifiable }}
      confirmLoading={busy}
      onCancel={onCancel}
      onOk={submit}
    >
      <Form
        form={form}
        layout="vertical"
        onValuesChange={(changed: Record<string, unknown>) => {
          // 地址变了要重新试算；只改原因不影响试算结果
          if (Object.keys(changed).some((k) => k !== "reason")) setPreview(undefined);
        }}
      >
        <Form.Item name="name" label={t("收件人")} rules={[{ required: true }]}>
          <Input aria-label={t("收件人")} />
        </Form.Item>
        <Form.Item name="phone" label={t("电话")}>
          <Input aria-label={t("电话")} />
        </Form.Item>
        <Form.Item name="line1" label={t("地址行 1")} rules={[{ required: true }]}>
          <Input aria-label={t("地址行 1")} />
        </Form.Item>
        <Form.Item name="line2" label={t("地址行 2")}>
          <Input aria-label={t("地址行 2")} />
        </Form.Item>
        <Space>
          <Form.Item name="city" label={t("城市")} rules={[{ required: true }]}>
            <Input aria-label={t("城市")} />
          </Form.Item>
          <Form.Item name="state" label={t("州")} rules={[{ required: true, len: 2 }]}>
            <Input aria-label={t("州")} maxLength={2} />
          </Form.Item>
          <Form.Item name="zip" label={t("邮编")} rules={[{ required: true }]}>
            <Input aria-label={t("邮编")} maxLength={10} />
          </Form.Item>
        </Space>
        <Form.Item name="reason" label={t("原因")} rules={[{ required: true, message: t("请填写原因") }]}>
          <Input.TextArea aria-label={t("原因")} rows={2} maxLength={200} />
        </Form.Item>
        <Button onClick={check}>{t("试算")}</Button>
      </Form>
      {preview && !preview.modifiable && (
        <Alert type="warning" style={{ marginTop: 12 }} message={ADDRESS_REASONS[preview.reasonCode ?? ""] ?? preview.reasonCode} />
      )}
      {preview?.modifiable && (
        <Descriptions size="small" column={1} style={{ marginTop: 12 }} aria-label={t("试算结果")}>
          <Descriptions.Item label={t("应退差额")}>{moneyText({ amount: preview.refundAmount?.amount ?? "0.00", currency: preview.refundAmount?.currency }, "—", currency)}</Descriptions.Item>
          <Descriptions.Item label={t("新的预计送达")}>{preview.newLatestDelivery ?? t("不变")}</Descriptions.Item>
          <Descriptions.Item label={t("剩余可改次数")}>{preview.remainingChanges}</Descriptions.Item>
        </Descriptions>
      )}
    </Modal>
  );
}
