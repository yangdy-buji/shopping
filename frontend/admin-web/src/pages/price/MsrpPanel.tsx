import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { App, Button, Form, Input, Modal, Space, Table } from "antd";
import { useState } from "react";
import { money, priceApi, time } from "./priceApi";

type Item = AdminComponents["schemas"]["PriceMsrpPendingItem"];
type PageData = { items?: Item[]; total?: number };

/** 依据是外部链接时才可点（只放行 http / https）。 */
function Evidence({ value }: { value?: string }) {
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
          { title: "依据", dataIndex: "evidenceRef", render: (v?: string) => <Evidence value={v} /> },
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
