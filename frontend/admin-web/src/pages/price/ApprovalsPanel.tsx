import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Form, Input, Modal, Space, Table, Tag } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { label } from "../../dict";
import { CHANGE_SOURCE_LABEL, HIT_LABEL, PRICE_TYPE_LABEL, money, priceApi, priceReasonText, time, type PriceApprovalItem } from "./priceApi";
import { t as tr } from "../../i18n";

/** 待审批改价（触发护栏且需主管审批）：通过即生效；驳回须填原因；不能审批自己发起的改价（后端校验）。 */
export function ApprovalsPanel() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [rejecting, setRejecting] = useState<PriceApprovalItem>();
  const list = useQuery({ queryKey: ["price-approvals", page], queryFn: () => priceApi.approvals(page) });

  const decide = async (r: PriceApprovalItem, approve: boolean, reason?: string) => {
    try {
      await priceApi.decide(r.id!, approve, reason);
      message.success(approve ? tr("已通过，价格已生效") : tr("已驳回"));
      setRejecting(undefined);
      qc.invalidateQueries({ queryKey: ["price-approvals"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };

  return (
    <>
      <Table<PriceApprovalItem>
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 420px)" }}
        rowKey="id"
        size="middle"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage }}
        columns={[
          { title: tr("提交时间"), dataIndex: "createdAt", render: time },
          { title: tr("商品 ID"), dataIndex: "offerId" },
          { title: tr("类型"), dataIndex: "priceType", render: (t: string) => PRICE_TYPE_LABEL[t] ?? t },
          { title: tr("当前价"), dataIndex: "currentAmount", render: money },
          { title: tr("新价"), dataIndex: "newAmount", render: money },
          { title: tr("命中护栏"), dataIndex: "hits", render: (hits: string[] = []) => hits.map((h) => <Tag key={h} color="orange">{HIT_LABEL[h] ?? h}</Tag>) },
          { title: tr("来源"), dataIndex: "source", render: (v?: string) => label(CHANGE_SOURCE_LABEL, v) },
          { title: tr("发起人"), dataIndex: "operatorId" },
          { title: tr("原因"), dataIndex: "reason", render: (v?: string) => priceReasonText(v) },
          {
            title: tr("操作"),
            render: (_, r) => (
              <Space>
                <Button size="small" type="primary" onClick={() => decide(r, true)}>
                  {tr("通过")}</Button>
                <Button size="small" danger onClick={() => setRejecting(r)}>
                  {tr("驳回")}</Button>
              </Space>
            ),
          },
        ]}
      />
      <Modal title={tr("驳回改价")} open={!!rejecting} onCancel={() => setRejecting(undefined)} footer={null} destroyOnHidden>
        <Form layout="vertical" onFinish={(v: { reason: string }) => decide(rejecting!, false, v.reason)}>
          <Form.Item label={tr("驳回原因")} name="reason" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Button type="primary" danger htmlType="submit">
            {tr("确认驳回")}</Button>
        </Form>
      </Modal>
    </>
  );
}
