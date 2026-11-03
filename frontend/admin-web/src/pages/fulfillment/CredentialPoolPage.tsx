import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Drawer, Form, Input, Modal, Space, Table, Tag } from "antd";
import { useState } from "react";
import {
  POOL_STATUS_LABELS,
  credentialApi,
  type CredentialPoolItem,
  type CredentialPoolRow,
  type VirtualFailureRow,
} from "./virtualApi";

type ImportValues = { offerId: string; batchNo: string; codes: string };

/**
 * 凭证池（专题“虚拟商品与租赁”“数字凭证”；迭代 5 切片 5A）：按商品看可用 / 已分配 / 已作废、导入（每行一条，同一批次号重复提交不重复导入）、
 * 明细（只显示指纹前 8 位，后台不可见凭证内容）与作废、发放异常队列（凭证不足）与人工重试。
 */
export function CredentialPoolPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const pools = useQuery({ queryKey: ["credential-pools"], queryFn: credentialApi.pools });
  const failures = useQuery({ queryKey: ["credential-failures"], queryFn: credentialApi.failures });
  const [importing, setImporting] = useState<string | null>(null);
  const [itemsOf, setItemsOf] = useState<CredentialPoolRow | null>(null);
  const [form] = Form.useForm<ImportValues>();
  const items = useQuery({
    queryKey: ["credential-items", itemsOf?.offerId],
    queryFn: () => credentialApi.items(itemsOf?.offerId ?? ""),
    enabled: !!itemsOf,
  });

  const refresh = () =>
    Promise.all([
      qc.invalidateQueries({ queryKey: ["credential-pools"] }),
      qc.invalidateQueries({ queryKey: ["credential-failures"] }),
      qc.invalidateQueries({ queryKey: ["credential-items"] }),
    ]);

  const submitImport = async () => {
    const v = await form.validateFields();
    try {
      const r = await credentialApi.importCodes(v);
      message.success(`导入 ${r.imported} 条，重复 ${r.duplicates} 条，无效 ${r.rejected} 条；当前可用 ${r.availableAfter}`);
      setImporting(null);
      form.resetFields();
      await refresh();
    } catch (e) {
      message.error(errorMessage(e, "导入失败"));
    }
  };

  const retry = async (row: VirtualFailureRow) => {
    try {
      await credentialApi.retry(row.orderNo ?? "");
      message.success("已重新发放");
      await refresh();
    } catch (e) {
      message.error(errorMessage(e, "重试失败"));
    }
  };

  const voidItem = async (row: CredentialPoolItem) => {
    try {
      await credentialApi.voidItem(row.id ?? "");
      message.success("已作废");
      await refresh();
    } catch (e) {
      message.error(errorMessage(e, "作废失败"));
    }
  };

  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Card
        title="凭证池"
        extra={
          <Button type="primary" onClick={() => setImporting("")}>
            导入凭证
          </Button>
        }
      >
        <Table<CredentialPoolRow>
          rowKey="offerId"
          size="small"
          loading={pools.isLoading}
          dataSource={pools.data ?? []}
          pagination={false}
          columns={[
            { title: "商品", render: (_, r) => r.title ?? r.offerId },
            { title: "SKU", dataIndex: "sellerSku" },
            {
              title: "可用",
              render: (_, r) => (r.low ? <Tag color="red">{r.available}</Tag> : r.available),
            },
            { title: "已分配", dataIndex: "allocated" },
            { title: "已作废", dataIndex: "voided" },
            {
              title: "操作",
              render: (_, r) => (
                <Space>
                  <Button size="small" onClick={() => setImporting(r.offerId ?? "")}>
                    补货
                  </Button>
                  <Button size="small" onClick={() => setItemsOf(r)}>
                    明细
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </Card>
      <Card title="发放异常（待处理）">
        <Table<VirtualFailureRow>
          rowKey="fulfillmentNo"
          size="small"
          loading={failures.isLoading}
          dataSource={failures.data ?? []}
          pagination={false}
          locale={{ emptyText: "没有待处理的发放异常" }}
          columns={[
            { title: "子单", dataIndex: "orderNo" },
            { title: "类型", dataIndex: "type" },
            { title: "原因", dataIndex: "lastError" },
            { title: "已重试", dataIndex: "retryCount" },
            {
              title: "下次自动重试",
              dataIndex: "nextRetryAt",
              render: (v: string) => (v ? new Date(v).toLocaleString("zh-CN") : "已转人工"),
            },
            {
              title: "操作",
              render: (_, r) => (
                <Button size="small" onClick={() => retry(r)}>
                  立即重试
                </Button>
              ),
            },
          ]}
        />
      </Card>
      <Modal
        open={importing !== null}
        title="导入凭证"
        okText="导入"
        onOk={submitImport}
        onCancel={() => setImporting(null)}
        destroyOnHidden
      >
        <Form form={form} layout="vertical" initialValues={{ offerId: importing ?? "", batchNo: "", codes: "" }}>
          <Form.Item name="offerId" label="商品 ID（offerId）" rules={[{ required: true }]}>
            <Input aria-label="商品 ID" />
          </Form.Item>
          <Form.Item name="batchNo" label="批次号" rules={[{ required: true, max: 64 }]}>
            <Input aria-label="批次号" placeholder="同一批次号重复提交不会重复导入" />
          </Form.Item>
          <Form.Item name="codes" label="凭证（每行一条）" rules={[{ required: true }]}>
            <Input.TextArea aria-label="凭证" rows={8} placeholder={"ABCD-EFGH-1234\nABCD-EFGH-5678"} />
          </Form.Item>
          <p>凭证导入后加密保存，后台不可查看内容；买家查看需二次验证。</p>
        </Form>
      </Modal>
      <Drawer open={!!itemsOf} title={`凭证明细 · ${itemsOf?.title ?? ""}`} width={720} onClose={() => setItemsOf(null)}>
        <Table<CredentialPoolItem>
          rowKey="id"
          size="small"
          loading={items.isLoading}
          dataSource={items.data?.items ?? []}
          pagination={false}
          columns={[
            { title: "批次", dataIndex: "batchNo" },
            { title: "指纹", dataIndex: "fingerprint" },
            { title: "状态", dataIndex: "status", render: (v: string) => POOL_STATUS_LABELS[v] ?? v },
            {
              title: "操作",
              render: (_, r) =>
                r.status === "AVAILABLE" ? (
                  <Button size="small" danger onClick={() => voidItem(r)}>
                    作废
                  </Button>
                ) : null,
            },
          ]}
        />
      </Drawer>
    </Space>
  );
}
