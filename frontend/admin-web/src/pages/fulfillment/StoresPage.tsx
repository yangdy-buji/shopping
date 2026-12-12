import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Form, Input, Modal, Select, Table, Tag } from "antd";
import { useState } from "react";
import { storeApi, type StoreItem, type StoreSaveRequest } from "./virtualApi";
import { t } from "../../i18n";
import { useBusinessZone } from "../../site";

/** 门店管理（服务券适用门店；迭代 5 切片 5A）：新建、修改（version 乐观锁）、启用 / 停用。 */
export function StoresPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const stores = useQuery({ queryKey: ["stores"], queryFn: storeApi.list });
  const [editing, setEditing] = useState<StoreItem | "new" | null>(null);
  const [form] = Form.useForm<StoreSaveRequest>();
  const zone = useBusinessZone();

  const open = (s: StoreItem | "new") => {
    setEditing(s);
    form.setFieldsValue(
      s === "new"
        ? { name: "", address: "", city: "", state: "", zip: "", timezone: zone, status: "ACTIVE" }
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
      message.success(t("已保存"));
      setEditing(null);
      await qc.invalidateQueries({ queryKey: ["stores"] });
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };

  return (
    <Card
      title={t("门店管理")}
      extra={
        <Button type="primary" onClick={() => open("new")}>
          {t("新建门店")}</Button>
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
          { title: t("名称"), dataIndex: "name" },
          { title: t("地址"), render: (_, s) => `${s.address}, ${s.city}, ${s.state} ${s.zip}` },
          { title: t("时区"), dataIndex: "timezone" },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (v: string) => (v === "ACTIVE" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>),
          },
          {
            title: t("操作"),
            width: 80,
            render: (_, s) => (
              <Button type="link" size="small" onClick={() => open(s)}>
                {t("编辑")}</Button>
            ),
          },
        ]}
      />
      <Modal open={editing !== null} title={editing === "new" ? t("新建门店") : t("编辑门店")} onOk={save} onCancel={() => setEditing(null)}>
        <Form form={form} layout="vertical">
          <Form.Item name="name" label={t("名称")} rules={[{ required: true, max: 128 }]}>
            <Input aria-label={t("名称")} />
          </Form.Item>
          <Form.Item name="address" label={t("街道地址")} rules={[{ required: true, max: 255 }]}>
            <Input aria-label={t("街道地址")} />
          </Form.Item>
          <Form.Item name="city" label={t("城市")} rules={[{ required: true }]}>
            <Input aria-label={t("城市")} />
          </Form.Item>
          <Form.Item name="state" label={t("州（两位字母）")} rules={[{ required: true, pattern: /^[A-Za-z]{2}$/ }]}>
            <Input aria-label={t("州")} maxLength={2} />
          </Form.Item>
          <Form.Item name="zip" label={t("邮编")} rules={[{ required: true }]}>
            <Input aria-label={t("邮编")} />
          </Form.Item>
          <Form.Item name="timezone" label={t("时区")}>
            <Input aria-label={t("时区")} />
          </Form.Item>
          <Form.Item name="status" label={t("状态")}>
            <Select
              aria-label={t("状态")}
              options={[
                { value: "ACTIVE", label: t("启用") },
                { value: "DISABLED", label: t("停用") },
              ]}
            />
          </Form.Item>
        </Form>
      </Modal>
    </Card>
  );
}
