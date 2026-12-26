import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, request } from "@yuanyuan/api-client";
import {
  Alert,
  App,
  Checkbox,
  Col,
  Input,
  Modal,
  Popconfirm,
  Row,
  Select,
  Space,
  Table,
  Tag,
} from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { t as tr } from "../../i18n";
import {
  type TagDefinition,
  base,
  post,
  STATUS,
  CAPABILITY,
  TARGETS,
  PROPAGATE,
  ENTITY,
  KIND,
  VALUE_TYPE,
  WRITER,
  options,
  names,
  listScroll,
  capsText,
  type DefineForm,
  toDefineRequest,
} from "./tagsShared";

export function DefinitionsTab({ creating, setCreating }: { creating: boolean; setCreating: (v: boolean) => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const me = session.data?.staffId;
  const canEdit = (session.data?.permissions ?? []).some((p) => p === "ext:definition" || p === "*");
  const [proposing, setProposing] = useState<TagDefinition>();
  const list = useQuery({
    queryKey: ["tag-definitions"],
    queryFn: () => request<TagDefinition[]>(`${base}/definitions`),
  });
  const act = async (work: () => Promise<unknown>, done = tr("已保存")) => {
    try {
      await work();
      message.success(done);
      qc.invalidateQueries({ queryKey: ["tag-definitions"] });
      return true;
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
      return false;
    }
  };
  const step = (r: TagDefinition, path: string) =>
    act(() => post(`/definitions/${encodeURIComponent(r.code!)}${path}`, { expectedVersion: r.version }));

  return (
    <>
      <Table<TagDefinition>
        rowKey="code"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={listScroll(360, 1250)}
        loading={list.isPending}
        dataSource={list.data}
        pagination={{ pageSize: 20, showSizeChanger: true, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("编码"), dataIndex: "code", width: 230, fixed: "left", render: (c: string) => <code>{c}</code> },
          { title: tr("类别"), dataIndex: "kind", width: 80, render: (v: string) => KIND[v] ?? v },
          { title: tr("值类型"), dataIndex: "valueType", width: 90, render: (v: string) => VALUE_TYPE[v] ?? v },
          { title: tr("适用实体"), dataIndex: "targets", width: 200, render: (t: string[]) => names(t, ENTITY) },
          { title: tr("传播"), dataIndex: "propagate", width: 260, render: (t: string[]) => names(t, ENTITY, " → ") || "—" },
          {
            title: tr("能力影响"),
            width: 140,
            render: (_, r) => (
              <Space direction="vertical" size={0}>
                <span>{capsText(r.capabilities)}</span>
                {r.audienceTag && <Tag color="purple">{tr("仅限会员标 {{code}}", { code: r.audienceTag })}</Tag>}
                {r.pendingCapabilities && <Tag color="gold">{tr("待复核：")}{capsText(r.pendingCapabilities)}</Tag>}
              </Space>
            ),
          },
          {
            title: tr("状态"),
            dataIndex: "status",
            width: 140,
            render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag>,
          },
          {
            title: tr("操作"),
            width: 170,
            fixed: "right",
            render: (_, r) =>
              canEdit && (
                <Space size={0}>
                  {r.status === "DRAFT" && (
                    <Button
                      size="small"
                      type="link"
                      disabled={(Object.keys(r.capabilities ?? {}).length > 0 || !!r.audienceTag) && r.createdBy === me}
                      title={tr("带能力影响或受众限制的定义须由另一人启用")}
                      onClick={() => step(r, "/activate")}
                    >
                      {tr("启用")}</Button>
                  )}
                  {r.status === "ACTIVE" && !r.pendingCapabilities && (
                    <Button size="small" type="link" onClick={() => setProposing(r)}>
                      {tr("改能力")}</Button>
                  )}
                  {r.pendingCapabilities && (
                    <>
                      <Button
                        size="small"
                        type="link"
                        disabled={r.pendingBy === me}
                        title={tr("提交人不能复核自己的变更")}
                        onClick={() => step(r, "/capabilities/approve")}
                      >
                        {tr("复核通过")}</Button>
                      <Button size="small" type="link" onClick={() => step(r, "/capabilities/reject")}>
                        {tr("驳回")}</Button>
                    </>
                  )}
                  {r.status === "ACTIVE" && (
                    <Popconfirm
                      title={tr("废弃这个定义？")}
                      description={tr("废弃后不能再新打这个标签，已打的继续生效。")}
                      onConfirm={() => step(r, "/deprecate")}
                    >
                      <Button size="small" type="link" danger>
                        {tr("废弃")}</Button>
                    </Popconfirm>
                  )}
                  {r.status === "DEPRECATED" && (
                    <Popconfirm
                      title={tr("退役这个定义？")}
                      description={tr("退役后已打的标签也不再生效，且不能恢复。")}
                      onConfirm={() => step(r, "/retire")}
                    >
                      <Button size="small" type="link" danger>
                        {tr("退役")}</Button>
                    </Popconfirm>
                  )}
                </Space>
              ),
          },
        ]}
      />
      <Modal title={tr("新建定义（草稿）")} open={creating} width={720} footer={null} destroyOnHidden onCancel={() => setCreating(false)}>
        <Form<DefineForm>
          layout="vertical"
          initialValues={{ kind: "TAG", valueType: "BOOL", writableBy: ["OPS"], enumValues: [{}] }}
          onFinish={async (v) => {
            if (await act(() => post("/definitions", toDefineRequest(v)))) {
              setCreating(false);
            }
          }}
        >
          <Form.Item name="code" label={tr("编码（plat.xxx）")} rules={[{ required: true, message: tr("请输入编码") }]}>
            <Input aria-label={tr("编码")} placeholder="plat.some_tag" />
          </Form.Item>
          <Row gutter={16}>
            <Col span={12}>
              <Form.Item name="kind" label={tr("类别")}>
                <Select aria-label={tr("类别")} options={options(["TAG", "ATTRIBUTE"], KIND)} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="valueType" label={tr("值类型")}>
                <Select aria-label={tr("值类型")} options={options(["BOOL", "ENUM", "STRING", "NUMBER", "JSON"], VALUE_TYPE)} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item noStyle shouldUpdate={(a, b) => a.valueType !== b.valueType}>
            {({ getFieldValue }) =>
              getFieldValue("valueType") === "ENUM" && (
                <Form.List
                  name="enumValues"
                  rules={[
                    {
                      validator: async (_, v?: { value?: string }[]) => {
                        if (!(v ?? []).some((e) => (e?.value ?? "").trim())) throw new Error(tr("请至少填写一个可选值"));
                      },
                    },
                  ]}
                >
                  {(fields, { add, remove }, { errors }) => (
                    <Form.Item label={tr("可选值")} required>
                      {fields.map((f) => (
                        <Row key={f.key} gutter={8} style={{ marginBottom: 8 }}>
                          <Col span={10}>
                            <Form.Item name={[f.name, "value"]} noStyle rules={[{ required: true, whitespace: true, message: tr("请输入值") }]}>
                              <Input aria-label={tr("可选值编码")} placeholder={tr("值，如 GIFT")} />
                            </Form.Item>
                          </Col>
                          <Col span={11}>
                            <Form.Item name={[f.name, "label"]} noStyle>
                              <Input aria-label={tr("可选值展示名")} placeholder={tr("展示名（可空，默认同值）")} />
                            </Form.Item>
                          </Col>
                          <Col span={3}>
                            <Button type="link" danger onClick={() => remove(f.name)}>
                              {tr("删除")}</Button>
                          </Col>
                        </Row>
                      ))}
                      <Button onClick={() => add({})}>{tr("+ 添加可选值")}</Button>
                      <Form.ErrorList errors={errors} />
                    </Form.Item>
                  )}
                </Form.List>
              )
            }
          </Form.Item>
          <Form.Item name="targets" label={tr("适用实体")} rules={[{ required: true, message: tr("请选择适用实体") }]}>
            <Select aria-label={tr("适用实体")} mode="multiple" options={options(TARGETS, ENTITY)} />
          </Form.Item>
          <Row gutter={16}>
            <Col span={12}>
              <Form.Item name="writableBy" label={tr("写入方")} rules={[{ required: true, message: tr("请选择写入方") }]}>
                <Select aria-label={tr("写入方")} mode="multiple" options={options(["OPS", "SYSTEM", "BUYER"], WRITER)} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="propagate" label={tr("传播链")} extra={tr("按选择顺序依次传播")}>
                <Select aria-label={tr("传播链")} mode="multiple" options={options(PROPAGATE, ENTITY)} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="capabilities" label={tr("能力影响（启用须另一人）")}>
            <Select
              aria-label={tr("能力影响")}
              mode="multiple"
              options={Object.entries(CAPABILITY).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Form.Item
            name="audienceTag"
            label={tr("受众（启用须另一人）")}
            extra={tr("选了以后，带这个标签的商品只有带所选会员标的用户能看、能买，也不会出现在搜索和列表里。")}
          >
            <Select
              aria-label={tr("受众")}
              allowClear
              options={(list.data ?? [])
                .filter((d) => d.status === "ACTIVE" && (d.targets ?? []).includes("USER"))
                .map((d) => ({ value: d.code!, label: d.code! }))}
            />
          </Form.Item>
          <Space>
            <Form.Item name="buyerVisible" valuePropName="checked">
              <Checkbox>{tr("买家可见")}</Checkbox>
            </Form.Item>
            <Form.Item name="requiredOnPurchase" valuePropName="checked">
              <Checkbox>{tr("下单必选")}</Checkbox>
            </Form.Item>
          </Space>
          <Button type="primary" htmlType="submit">
            {tr("保存草稿")}</Button>
        </Form>
      </Modal>
      <Modal
        title={tr("改能力：{{value}}", { value: proposing?.code ?? "" })}
        open={!!proposing}
        footer={null}
        destroyOnHidden
        onCancel={() => setProposing(undefined)}
      >
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tr("提交后要另一人复核，通过后持有该标签的商品重算能力。")} />
        <Form<{ capabilities?: string[] }>
          layout="vertical"
          initialValues={{ capabilities: Object.keys(proposing?.capabilities ?? {}) }}
          onFinish={async (v) => {
            const ok = await act(() =>
              post(`/definitions/${encodeURIComponent(proposing!.code!)}/capabilities`, {
                capabilities: Object.fromEntries((v.capabilities ?? []).map((c) => [c, false])),
                expectedVersion: proposing!.version,
              }),
            );
            if (ok) setProposing(undefined);
          }}
        >
          <Form.Item name="capabilities" label={tr("能力影响")}>
            <Select
              aria-label={tr("新能力")}
              mode="multiple"
              options={Object.entries(CAPABILITY).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {tr("提交复核")}</Button>
        </Form>
      </Modal>
    </>
  );
}
