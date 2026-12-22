import { moneyText } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  Alert,
  App,
  Button,
  Card,
  Form,
  Input,
  Modal,
  Segmented,
  Space,
  Table,
  Tag,
  Typography,
} from "antd";
import { useState } from "react";
import {
  REFUND_EXCEPTION_ACTION_LABELS,
  REFUND_EXCEPTION_TYPES,
  refundExceptionApi,
  type RefundExceptionAction,
  type RefundExceptionRow,
} from "./refundExceptionApi";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string) => (v ? formatSiteTime(v) : "—");

/** 渠道幂等键 24 小时有效：首次提交超过 23 小时的不能按原尝试号重发（review 2026-12-21 S3，后端同一判定，后端给 resubmitWindowExpired）。 */
const RESUBMIT_EXPIRED = () => t("首次提交已超过 23 小时，重新提交可能重复退款：请到支付渠道后台核对后标记。");

/** 类型说明；超过重发期限时换成期限提示（类型说明里的“未退可重新提交”此时不适用）。 */
const hintOf = (r: RefundExceptionRow) =>
  r.resubmitWindowExpired ? RESUBMIT_EXPIRED() : REFUND_EXCEPTION_TYPES[r.type ?? ""]?.hint;

/**
 * 支付与退款 · 退款异常（payment:refund:exception；review 跟进 B）：系统不会自动处理的三类退款问题——成功后又失败、自动重发超限、渠道已全额退款。
 * 默认显示待处理；每条按类型给出可执行的动作，处理须填备注（记审计）。渠道结果到达后“重发超限 / 渠道已退”会自动关闭。
 */
export function RefundExceptionsPage() {
  const [status, setStatus] = useState<string>("OPEN");
  const [page, setPage] = useState(1);
  const [acting, setActing] = useState<{
    row: RefundExceptionRow;
    action: RefundExceptionAction;
  }>();
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["refund-exceptions", status, page],
    queryFn: () =>
      refundExceptionApi.list(status === "ALL" ? undefined : status, page),
  });
  return (
    <Card title={t("退款异常")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Segmented
          aria-label={t("状态")}
          value={status}
          onChange={(v) => {
            setPage(1);
            setStatus(String(v));
          }}
          options={[
            { value: "OPEN", label: t("待处理") },
            { value: "RESOLVED", label: t("已处理") },
            { value: "ALL", label: t("全部") },
          ]}
        />
        {list.isError && (
          <Alert
            type="error"
            showIcon
            message={errorMessage(list.error, t("加载失败"))}
          />
        )}
        <Table<RefundExceptionRow>
          rowKey="id"
          loading={list.isPending}
          dataSource={list.data?.items}
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ y: "calc(100vh - 344px)" }}
          pagination={{
            current: page,
            pageSize: 20,
            total: list.data?.total,
            onChange: setPage,
            showSizeChanger: false,
            showTotal: (n) => t("共 {{n}} 条", { n }),
          }}
          expandable={{
            expandedRowRender: (r) => (
              <Typography.Paragraph style={{ margin: 0 }}>
                {hintOf(r)}
              </Typography.Paragraph>
            ),
          }}
          columns={[
            {
              title: t("类型"),
              dataIndex: "type",
              render: (v: string) => (
                <Tag color={REFUND_EXCEPTION_TYPES[v]?.color}>
                  {REFUND_EXCEPTION_TYPES[v]?.label ?? v}
                </Tag>
              ),
            },
            { title: t("退款单号"), dataIndex: "refundNo" },
            {
              title: t("业务"),
              render: (_, r) => `${r.bizType ?? "—"} ${r.bizNo ?? ""}`,
            },
            {
              title: t("金额"),
              dataIndex: "amount",
              render: (m?: { amount?: string; currency?: string }) => moneyText(m),
            },
            {
              title: t("渠道代码"),
              dataIndex: "failCode",
              render: (v?: string) => v ?? "—",
            },
            { title: t("退款单状态"), dataIndex: "refundStatus" },
            { title: t("登记时间"), dataIndex: "createdAt", render: time },
            {
              title: t("处理"),
              render: (_, r) =>
                r.status === "OPEN" ? (
                  <Space size={4} wrap>
                    {r.resubmitWindowExpired && (
                      <Typography.Text type="warning">
                        {RESUBMIT_EXPIRED()}
                      </Typography.Text>
                    )}
                    {(r.allowedActions as RefundExceptionAction[] | undefined)
                      ?.filter(
                        (a) => !(r.resubmitWindowExpired && a === "RESUBMIT"),
                      )
                      .map((a) => (
                        <Button
                          key={a}
                          size="small"
                          onClick={() => setActing({ row: r, action: a })}
                        >
                          {REFUND_EXCEPTION_ACTION_LABELS[a] ?? a}
                        </Button>
                      ))}
                  </Space>
                ) : (
                  <span>
                    {r.resolution === "AUTO"
                      ? t("渠道结果到达自动关闭")
                      : (REFUND_EXCEPTION_ACTION_LABELS[
                          r.resolution as RefundExceptionAction
                        ] ?? r.resolution)}
                    {r.remark ? `：${r.remark}` : ""}
                  </span>
                ),
            },
          ]}
        />
      </Space>
      {acting && (
        <ResolveModal {...acting} onClose={() => setActing(undefined)} />
      )}
    </Card>
  );
}

function ResolveModal({
  row,
  action,
  onClose,
}: {
  row: RefundExceptionRow;
  action: RefundExceptionAction;
  onClose: () => void;
}) {
  const qc = useQueryClient();
  const { message } = App.useApp();
  const [form] = Form.useForm<{ remark: string }>();
  const [saving, setSaving] = useState(false);
  const submit = async () => {
    let remark: string;
    try {
      ({ remark } = await form.validateFields());
    } catch {
      return; // 表单已显示校验提示
    }
    setSaving(true);
    try {
      await refundExceptionApi.resolve(row.id ?? "", action, remark.trim());
      message.success(t("已处理"));
      await qc.invalidateQueries({ queryKey: ["refund-exceptions"] });
      onClose();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal
      open
      title={`${REFUND_EXCEPTION_ACTION_LABELS[action]}：${row.refundNo}`}
      okText={t("确认")}
      confirmLoading={saving}
      onOk={submit}
      onCancel={onClose}
    >
      <Typography.Paragraph type="secondary">
        {hintOf(row)}
      </Typography.Paragraph>
      <Form form={form} layout="vertical">
        <Form.Item
          name="remark"
          label={t("备注（核对结果）")}
          rules={[{ required: true, whitespace: true, message: t("请填写备注") }]}
        >
          <Input.TextArea
            aria-label={t("备注")}
            maxLength={500}
            autoSize={{ minRows: 2, maxRows: 6 }}
          />
        </Form.Item>
      </Form>
    </Modal>
  );
}
