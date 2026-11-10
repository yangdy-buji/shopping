import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { App, Button, Form, Input, Modal, Space, Table } from "antd";
import { useState } from "react";
import { money, priceApi, time } from "./priceApi";

type Item = AdminComponents["schemas"]["PriceMsrpPendingItem"];
type PageData = { items?: Item[]; total?: number };

/** 上传依据文件（PDF / 图片 ≤ 10 MB，私有），成功后把文件键填进同一表单的 evidenceRef。 */
export function MsrpEvidenceUpload({ offerId }: { offerId: string }) {
  const { message } = App.useApp();
  const form = Form.useFormInstance();
  const [busy, setBusy] = useState(false);
  const pick = async (file?: File) => {
    if (!file) return;
    setBusy(true);
    try {
      form.setFieldValue("evidenceRef", await priceApi.uploadMsrpEvidence(offerId, file));
      message.success("已上传");
    } catch (e) {
      message.error(errorMessage(e, "上传失败"));
    } finally {
      setBusy(false);
    }
  };
  return (
    <label style={{ marginRight: 8 }}>
      <input
        type="file"
        aria-label="上传 MSRP 依据"
        accept="application/pdf,image/png,image/jpeg,image/webp"
        disabled={busy}
        style={{ maxWidth: 200 }}
        onChange={(e) => pick(e.target.files?.[0])}
      />
    </label>
  );
}

/** 依据：上传的文件给签名查看按钮；外部链接只放行 http / https；其余按文字显示。 */
function Evidence({ value, priceId }: { value?: string; priceId?: string }) {
  const { message } = App.useApp();
  if (value?.startsWith("price/msrp/") && priceId) {
    const open = () =>
      priceApi.msrpEvidenceUrl(priceId, value).then(
        (r) => window.open(r.url, "_blank", "noopener"),
        (e) => message.error(errorMessage(e, "打开失败")),
      );
    return (
      <Button size="small" type="link" onClick={open}>
        查看文件
      </Button>
    );
  }
  if (value && /^https?:\/\//i.test(value)) {
    return (
      <a href={value} target="_blank" rel="noreferrer noopener">
        {value}
      </a>
    );
  }
  return <>{value}</>;
}

/** MSRP 核验队列（管理后台 #21，变更 iteration-5 #249）：通过后 90 天内可作划线价，驳回须填原因。 */
export function MsrpPanel() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [rejecting, setRejecting] = useState<Item>();
  const list = useQuery({
    queryKey: ["price-msrp-pending", page],
    queryFn: () => request<PageData>(`/api/admin/v1/prices/msrp/pending?page=${page}&size=20`),
  });
  const decide = async (r: Item, approve: boolean, reason?: string) => {
    try {
      await priceApi.verifyMsrp(r.priceId!, approve, reason);
      message.success(approve ? "已核验，90 天内可作划线价" : "已驳回");
      setRejecting(undefined);
      qc.invalidateQueries({ queryKey: ["price-msrp-pending"] });
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
    }
  };
  return (
    <>
      <Table<Item>
        rowKey="priceId"
        size="small"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage }}
        columns={[
          { title: "提交时间", dataIndex: "createdAt", render: time },
          { title: "offer", dataIndex: "offerId" },
          { title: "MSRP", dataIndex: "amount", render: money },
          { title: "依据", dataIndex: "evidenceRef", render: (v: string | undefined, r) => <Evidence value={v} priceId={r.priceId} /> },
          { title: "提交人", dataIndex: "createdBy" },
          {
            title: "操作",
            render: (_, r) => (
              <Space>
                <Button size="small" type="primary" onClick={() => decide(r, true)}>
                  核验通过
                </Button>
                <Button size="small" danger onClick={() => setRejecting(r)}>
                  驳回
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Modal title="驳回 MSRP" open={!!rejecting} onCancel={() => setRejecting(undefined)} footer={null} destroyOnHidden>
        <Form layout="vertical" onFinish={(v: { reason: string }) => decide(rejecting!, false, v.reason)}>
          <Form.Item label="驳回原因" name="reason" rules={[{ required: true }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            确认驳回
          </Button>
        </Form>
      </Modal>
    </>
  );
}
