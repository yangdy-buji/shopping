import { useQuery } from "@tanstack/react-query";
import { errorMessage, request, randomUuid } from "@yuanyuan/api-client";
import {
  App,
  Card,
  Checkbox,
  DatePicker,
  Input,
  Select,
  Space,
  Table,
  Tag,
} from "antd";
import { Button, Form } from "../../ui/async";
import type { Dayjs } from "dayjs";
import { useState } from "react";
import { label } from "../../dict";
import { t as tr } from "../../i18n";
import { formatSiteTime } from "../../siteTime";
import {
  type S,
  type TagDefinition,
  type EntityTag,
  base,
  post,
  TAG_SOURCE,
  TAG_STATUS,
  ENTITY_TYPES,
  ENTITY,
  options,
} from "./tagsShared";

export function InstancesTab() {
  const { message } = App.useApp();
  const [target, setTarget] = useState<{ entityType: string; entityId: string }>();
  const [rows, setRows] = useState<EntityTag[]>();
  const defs = useQuery({
    queryKey: ["tag-definitions"],
    queryFn: () => request<TagDefinition[]>(`${base}/definitions`),
  });
  const codes = (defs.data ?? [])
    .filter((d) => d.status === "ACTIVE" && (!target || (d.targets ?? []).includes(target.entityType)))
    .map((d) => ({ value: d.code!, label: d.code! }));
  const path = () => `/entities/${target!.entityType}/${encodeURIComponent(target!.entityId)}`;
  const load = async (t: { entityType: string; entityId: string }) => {
    setTarget(t);
    try {
      setRows(await request<EntityTag[]>(`${base}/entities/${t.entityType}/${encodeURIComponent(t.entityId)}`));
    } catch (e) {
      message.error(errorMessage(e, tr("查询失败")));
    }
  };
  const run = async (work: () => Promise<EntityTag[]>) => {
    try {
      setRows(await work());
      message.success(tr("已保存"));
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      <Form layout="inline" initialValues={{ entityType: "OFFER" }} onFinish={load}>
        <Form.Item name="entityType" label={tr("实体")}>
          <Select aria-label={tr("实体类型")} style={{ width: 200 }} options={options(ENTITY_TYPES, ENTITY)} />
        </Form.Item>
        <Form.Item name="entityId" label={tr("ID / 单号")} rules={[{ required: true, message: tr("请输入 ID 或单号") }]}>
          <Input aria-label={tr("实体 ID")} style={{ width: 240 }} />
        </Form.Item>
        <Button type="primary" htmlType="submit">{tr("查询")}</Button>
      </Form>
      {target && (
        <>
          <Table<EntityTag>
            rowKey="code"
            size="middle"
            pagination={false}
            dataSource={rows}
            columns={[
              { title: tr("标签"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
              { title: tr("值"), dataIndex: "value", render: (v: string) => v || "—" },
              { title: tr("来源"), dataIndex: "source", render: (v?: string) => label(TAG_SOURCE, v) },
              {
                title: tr("状态"),
                dataIndex: "status",
                render: (v?: string) => <Tag color={v === "ACTIVE" ? "green" : "default"}>{label(TAG_STATUS, v)}</Tag>,
              },
              { title: tr("到期"), dataIndex: "expireAt", render: (v?: string) => (v ? formatSiteTime(v) : "—") },
              {
                title: tr("操作"),
                render: (_, r) =>
                  r.status === "ACTIVE" && (
                    <Button
                      size="small"
                      type="link"
                      danger
                      onClick={() =>
                        run(() => request<EntityTag[]>(`${base}${path()}/${encodeURIComponent(r.code!)}`, { method: "DELETE" }))
                      }
                    >
                      {tr("撤标")}</Button>
                  ),
              },
            ]}
          />
          <Form
            layout="inline"
            onFinish={(v: { code: string; value?: string; expireAt?: Dayjs | null }) =>
              run(() =>
                post<EntityTag[]>(path(), {
                  code: v.code,
                  value: v.value,
                  expireAt: v.expireAt ? v.expireAt.toDate().toISOString() : undefined,
                }),
              )
            }
          >
            <Form.Item name="code" label={tr("打标")} rules={[{ required: true, message: tr("请选择标签") }]}>
              <Select aria-label={tr("标签")} style={{ width: 240 }} options={codes} showSearch />
            </Form.Item>
            <Form.Item name="value" label={tr("值")}>
              <Input aria-label={tr("标签值")} style={{ width: 200 }} placeholder={tr("是否类标签可不填")} />
            </Form.Item>
            <Form.Item name="expireAt" label={tr("到期（商品标、会员标）")}>
              <DatePicker aria-label={tr("到期时间")} showTime style={{ width: 200 }} placeholder={tr("不填为长期")} />
            </Form.Item>
            <Button type="primary" htmlType="submit">
              {tr("打标")}</Button>
          </Form>
        </>
      )}
      <Card size="small" title={tr("批量打标（商品与 offer，一次最多 500 个）")}>
        <Form
          layout="vertical"
          initialValues={{ entityType: "OFFER" }}
          onFinish={async (v: { entityType: string; ids: string; code: string; value?: string }) => {
            try {
              const r = await post<S["BatchTagResponse"]>("/batch", {
                batchNo: randomUuid(),
                entityType: v.entityType,
                entityIds: v.ids.split(/[\s,]+/).filter(Boolean),
                code: v.code,
                value: v.value,
              });
              message.success(tr("成功 {{succeeded}} 个，失败 {{failed}} 个", { succeeded: r.succeeded, failed: r.failed }));
            } catch (e) {
              message.error(errorMessage(e, tr("操作失败")));
            }
          }}
        >
          <Space wrap>
            <Form.Item name="entityType" label={tr("实体")}>
              <Select aria-label={tr("批量实体类型")} style={{ width: 200 }} options={options(["PRODUCT", "OFFER"], ENTITY)} />
            </Form.Item>
            <Form.Item name="code" label={tr("标签")} rules={[{ required: true, message: tr("请选择标签") }]}>
              <Select
                aria-label={tr("批量标签")}
                style={{ width: 240 }}
                showSearch
                options={(defs.data ?? [])
                  .filter((d) => d.status === "ACTIVE")
                  .map((d) => ({ value: d.code!, label: d.code! }))}
              />
            </Form.Item>
            <Form.Item name="value" label={tr("值")}>
              <Input aria-label={tr("批量值")} style={{ width: 200 }} />
            </Form.Item>
          </Space>
          <Form.Item
            name="ids"
            label={tr("ID（逗号或换行分隔）")}
            rules={[
              { required: true, message: tr("请输入 ID") },
              {
                validator: async (_, v?: string) => {
                  if ((v ?? "").split(/[\s,]+/).filter(Boolean).length > 500) throw new Error(tr("一次最多 500 个，请分批提交"));
                },
              },
            ]}
          >
            <Input.TextArea aria-label={tr("批量 ID")} rows={3} />
          </Form.Item>
          <Button htmlType="submit">{tr("批量打标")}</Button>
        </Form>
      </Card>
      <Card size="small" title={tr("商品上买家可选属性（如礼品装箱单）")}>
        <Form
          layout="inline"
          onFinish={async (v: { offerId: string; code: string; values: string[]; required?: boolean }) => {
            try {
              await request(`${base}/offers/${encodeURIComponent(v.offerId)}/attr-options`, {
                method: "PUT",
                body: {
                  options: [
                    { code: v.code, values: v.values.map((x) => x.trim()).filter(Boolean), required: !!v.required },
                  ],
                },
              });
              message.success(tr("已保存"));
            } catch (e) {
              message.error(errorMessage(e, tr("操作失败")));
            }
          }}
        >
          <Form.Item name="offerId" label={tr("商品 ID")} rules={[{ required: true, message: tr("请输入商品 ID") }]}>
            <Input aria-label={tr("可选属性 offer")} style={{ width: 200 }} />
          </Form.Item>
          <Form.Item name="code" label={tr("属性")} rules={[{ required: true, message: tr("请选择") }]}>
            <Select
              aria-label={tr("可选属性")}
              style={{ width: 200 }}
              options={(defs.data ?? [])
                .filter((d) => d.status === "ACTIVE" && (d.targets ?? []).includes("CART_ITEM"))
                .map((d) => ({ value: d.code!, label: d.code! }))}
            />
          </Form.Item>
          <Form.Item name="values" label={tr("可选值")} rules={[{ required: true, type: "array", min: 1, message: tr("请至少输入一个可选值") }]}>
            <Select
              mode="tags"
              aria-label={tr("可选值列表")}
              style={{ width: 260 }}
              tokenSeparators={[",", " "]}
              open={false}
              suffixIcon={null}
              placeholder={tr("输入后回车，如 STANDARD")}
            />
          </Form.Item>
          <Form.Item name="required" valuePropName="checked">
            <Checkbox>{tr("必选")}</Checkbox>
          </Form.Item>
          <Button htmlType="submit">{tr("保存")}</Button>
        </Form>
      </Card>
    </Space>
  );
}
