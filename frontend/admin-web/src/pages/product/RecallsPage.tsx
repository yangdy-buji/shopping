import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Col, Form, Input, Modal, Row, Select, Table, Tag } from "antd";
import { useState } from "react";
import { Link, useNavigate } from "react-router";
import { invalidIds, RECALL_STATUS, REMEDY, recallApi, splitIds, type RecallItem } from "./recallApi";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

interface OpenForm {
  productIds?: string;
  offerIds?: string;
  title: string;
  hazard: string;
  remedy: string;
  cpscRef?: string;
  noticeUrl?: string;
  noticeText: string;
}

/** id 输入框校验：任何非数字片段都报错（召回不能撤销，不静默丢弃）。 */
function idsValidator(_: unknown, value?: string) {
  const bad = invalidIds(value);
  return bad.length ? Promise.reject(new Error(t("不是有效的 id：{{value}}", { value: bad.join("、") }))) : Promise.resolve();
}

/** 召回单列表与发起（管理后台 #18“召回单”；产品召回会封禁产品与全部商家商品）。 */
export function RecallsPage() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [status, setStatus] = useState<string>();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<OpenForm>();
  const list = useQuery({
    queryKey: ["recalls", page, status],
    queryFn: () => recallApi.list(page, status),
  });
  const create = useMutation({
    mutationFn: (v: OpenForm) =>
      recallApi.open({
        productIds: splitIds(v.productIds),
        offerIds: splitIds(v.offerIds),
        title: v.title,
        hazard: v.hazard,
        remedy: v.remedy as "REFUND" | "REPLACE" | "REPAIR",
        cpscRef: v.cpscRef,
        noticeUrl: v.noticeUrl,
        noticeText: v.noticeText,
      }),
    onSuccess: (r) => {
      message.success(t("召回已发起"));
      setOpen(false);
      form.resetFields();
      qc.invalidateQueries({ queryKey: ["recalls"] });
      if (r.recallNo) navigate(`/recalls/${r.recallNo}`);
    },
    onError: (e) => void message.error(errorMessage(e, t("发起召回失败"))),
  });

  return (
    <Card
      title={t("召回单")}
      extra={
        <Button type="primary" danger onClick={() => setOpen(true)}>
          {t("发起召回")}</Button>
      }
    >
      <Select
        allowClear
        placeholder={t("全部状态")}
        aria-label={t("召回状态")}
        style={{ width: 200, marginBottom: 16 }}
        value={status}
        onChange={(v) => {
          setPage(1);
          setStatus(v);
        }}
        options={Object.entries(RECALL_STATUS).map(([value, s]) => ({
          value,
          label: s.label,
        }))}
      />
      <Table<RecallItem>
        rowKey="recallNo"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1100, y: "calc(100vh - 380px)" }}
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{
          current: page,
          pageSize: 20,
          total: list.data?.total,
          onChange: setPage,
          showTotal: (n) => t("共 {{n}} 条", { n }),
        }}
        columns={[
          {
            title: t("召回单号"),
            dataIndex: "recallNo",
            width: 180,
            render: (no: string) => <Link to={`/recalls/${no}`}>{no}</Link>,
          },
          { title: t("标题"), dataIndex: "title", ellipsis: true },
          {
            title: t("补救方式"),
            dataIndex: "remedy",
            width: 130,
            render: (r: string) => <span style={{ whiteSpace: "nowrap" }}>{REMEDY[r] ?? r}</span>,
          },
          {
            title: t("CPSC 编号"),
            dataIndex: "cpscRef",
            width: 120,
            render: (v?: string) => v || "—",
          },
          {
            title: t("范围"),
            width: 180,
            render: (_, r) => t("{{value}} 个产品 / {{value2}} 个商品", { value: r.productIds?.length ?? 0, value2: r.offerIds?.length ?? 0 }),
          },
          {
            title: t("状态"),
            dataIndex: "status",
            width: 100,
            render: (s: string) => <Tag color={RECALL_STATUS[s]?.color}>{RECALL_STATUS[s]?.label ?? s}</Tag>,
          },
          {
            title: t("发起时间"),
            dataIndex: "createdAt",
            width: 170,
            render: (v?: string) => (v ? formatSiteTime(v) : ""),
          },
        ]}
      />
      <Modal
        title={t("发起召回")}
        open={open}
        okText={t("发起召回")}
        okButtonProps={{ danger: true, loading: create.isPending }}
        onOk={() => form.submit()}
        onCancel={() => setOpen(false)}
        width={640}
      >
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={t("按产品召回会封禁产品并下架全部商家商品；已付款未发货的订单行自动拦截退款，已发货的买家会收到召回通知并可申请补救（免退货）。")}
        />
        <Form<OpenForm> form={form} layout="vertical" onFinish={(v) => create.mutate(v)} initialValues={{ remedy: "REFUND" }}>
          <Row gutter={16}>
            <Col span={12}>
              <Form.Item name="productIds" label={t("产品 ID（按产品召回）")} extra={t("多个用逗号或换行分隔")} rules={[{ validator: idsValidator }]}>
                <Input.TextArea rows={2} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="offerIds" label={t("商品 ID（只召回指定商品）")} extra={t("多个用逗号或换行分隔")} rules={[{ validator: idsValidator }]}>
                <Input.TextArea rows={2} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="title" label={t("公告标题（英文，买家可见）")} rules={[{ required: true, max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="hazard" label={t("危害说明（英文）")} rules={[{ required: true, max: 512 }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
          <Row gutter={16}>
            <Col span={12}>
              <Form.Item name="remedy" label={t("补救方式")} rules={[{ required: true }]}>
                <Select
                  options={Object.entries(REMEDY).map(([value, label]) => ({
                    value,
                    label,
                  }))}
                />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="cpscRef" label={t("CPSC 编号")} rules={[{ max: 64 }]}>
                <Input />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="noticeUrl" label={t("外部公告链接")} rules={[{ type: "url", max: 512 }]}>
            <Input placeholder="https://www.cpsc.gov/Recalls/…" />
          </Form.Item>
          <Form.Item name="noticeText" label={t("公告正文（英文，买家可见）")} rules={[{ required: true, max: 5000 }]}>
            <Input.TextArea rows={5} />
          </Form.Item>
        </Form>
      </Modal>
    </Card>
  );
}
