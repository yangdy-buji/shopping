import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Form, Input, Modal, Select, Table, Tag } from "antd";
import { useState } from "react";
import { storeApi, type StoreItem, type StoreSaveRequest } from "./virtualApi";

/** 门店管理（服务券适用门店；迭代 5 切片 5A）：新建、修改（version 乐观锁）、启用 / 停用。 */
export function StoresPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const stores = useQuery({ queryKey: ["stores"], queryFn: storeApi.list });
  const [editing, setEditing] = useState<StoreItem | "new" | null>(null);
  const [form] = Form.useForm<StoreSaveRequest>();

  const open = (s: StoreItem | "new") => {
    setEditing(s);
    form.setFieldsValue(
      s === "new"
        ? { name: "", address: "", city: "", state: "", zip: "", timezone: "America/Los_Angeles", status: "ACTIVE" }
        : s,
    );
  };

  const save = async () => {
    const v = await form.validateFields();
    try {
      if (editing === "new") {
        await storeApi.create(v);
      } else if (editing) {
        await storeApi.update(editing.id ?? "", { ...v, version: editing.version });
      }
      message.success("已保存");
      setEditing(null);
      await qc.invalidateQueries({ queryKey: ["stores"] });
    } catch (e) {
      message.error(errorMessage(e, "保存失败"));
    }
  };

  return (
    <Card
      title="门店管理"
      extra={
        <Button type="primary" onClick={() => open("new")}>
          新建门店
        </Button>
      }
    >
      <Table<StoreItem>
        rowKey="id"
        size="small"
        loading={stores.isLoading}
        dataSource={stores.data ?? []}
        pagination={false}
        columns={[
          { title: "ID", dataIndex: "id" },
          { title: "名称", dataIndex: "name" },
          { title: "地址", render: (_, s) => `${s.address}, ${s.city}, ${s.state} ${s.zip}` },
          { title: "时区", dataIndex: "timezone" },
          {
            title: "状态",
            dataIndex: "status",
            render: (v: string) => (v === "ACTIVE" ? <Tag color="green">启用</Tag> : <Tag>停用</Tag>),
          },
          {
            title: "操作",
            render: (_, s) => (
              <Button size="small" onClick={() => open(s)}>
                编辑
              </Button>
            ),
          },
        ]}
      />
      <Modal open={editing !== null} title={editing === "new" ? "新建门店" : "编辑门店"} onOk={save} onCancel={() => setEditing(null)}>
        <Form form={form} layout="vertical">
          <Form.Item name="name" label="名称" rules={[{ required: true, max: 128 }]}>
            <Input aria-label="名称" />
          </Form.Item>
          <Form.Item name="address" label="街道地址" rules={[{ required: true, max: 255 }]}>
            <Input aria-label="街道地址" />
          </Form.Item>
          <Form.Item name="city" label="城市" rules={[{ required: true }]}>
            <Input aria-label="城市" />
          </Form.Item>
          <Form.Item name="state" label="州（两位字母）" rules={[{ required: true, pattern: /^[A-Za-z]{2}$/ }]}>
            <Input aria-label="州" maxLength={2} />
          </Form.Item>
          <Form.Item name="zip" label="邮编" rules={[{ required: true }]}>
            <Input aria-label="邮编" />
          </Form.Item>
          <Form.Item name="timezone" label="时区">
            <Input aria-label="时区" />
          </Form.Item>
          <Form.Item name="status" label="状态">
            <Select
              aria-label="状态"
              options={[
                { value: "ACTIVE", label: "启用" },
                { value: "DISABLED", label: "停用" },
              ]}
            />
          </Form.Item>
        </Form>
      </Modal>
    </Card>
  );
}
