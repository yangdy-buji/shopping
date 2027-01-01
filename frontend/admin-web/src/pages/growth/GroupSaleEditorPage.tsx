import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Col, Empty, Form, Image, Input, Modal, Popconfirm, Row, Select, Space, Spin, Table, Tag, Typography } from "antd";
import { useEffect, useState } from "react";
import { useNavigate, useParams } from "react-router";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { currencyPrefix, currencySymbol, useBusinessZone, useChinaSite } from "../../site";
import { ProductScopeSelect } from "../promotion/ScopeFields";
import {
  fromLocalInput,
  type GroupSale,
  groupSaleApi,
  type GroupSaleChannel,
  groupSaleStatus,
  groupSaleStatusColor,
  toLocalInput,
} from "./groupSaleApi";
import { drawCard } from "./groupSaleCard";

type FormValues = { title: string; endsAt: string; productIds: string[]; deliveryModes: string[]; messageText?: string };

const MAX_ITEMS = 8;

/**
 * 新建 / 修改一期群选（cn-#168）。第一件商品是主推，卡片图只放它。保存时自动拼卡片图：先存商品，用后端返回的现价与主图
 * 在浏览器里拼图、上传，再存图片地址；主推商品和它的价格没变就不重新拼。
 */
export function GroupSaleEditorPage() {
  const { saleId = "new" } = useParams();
  const isNew = saleId === "new";
  const nav = useNavigate();
  const qc = useQueryClient();
  const { message } = App.useApp();
  const { data: session } = useStaffSession();
  const canEdit = (session?.permissions ?? []).some((p) => p === "*" || p === "growth:edit");
  const zone = useBusinessZone();
  const symbol = currencySymbol(useChinaSite());
  const [form] = Form.useForm<FormValues>();
  const [busy, setBusy] = useState(false);
  const [groupName, setGroupName] = useState("");
  const [qrFor, setQrFor] = useState<GroupSaleChannel | null>(null);
  const key = ["group-sale", saleId];
  const detail = useQuery({ queryKey: key, queryFn: () => groupSaleApi.get(saleId), enabled: !isNew });
  const sale = isNew ? undefined : detail.data;
  const version = sale?.version;

  useEffect(() => {
    if (!sale) return;
    form.setFieldsValue({
      title: sale.title,
      endsAt: toLocalInput(sale.endsAt, zone),
      productIds: sale.items.map((i) => i.productId),
      deliveryModes: sale.deliveryModes,
      messageText: sale.messageText ?? "",
    });
    // 只在换了一期或保存出新版本时回填，免得后台刷新冲掉正在填的内容
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [saleId, version, zone, form]);

  const put = (s: GroupSale) => {
    qc.setQueryData(["group-sale", s.saleId], s);
    void qc.invalidateQueries({ queryKey: ["group-sales"] });
  };

  const run = async (work: () => Promise<GroupSale>, done: string, failed: string) => {
    setBusy(true);
    try {
      const s = await work();
      put(s);
      message.success(done);
      return s;
    } catch (e) {
      message.error(errorMessage(e, failed));
      return undefined;
    } finally {
      setBusy(false);
    }
  };

  const save = async () => {
    // 校验不过时表单里已标出原因
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return undefined;
    const body = {
      title: v.title.trim(),
      endsAt: fromLocalInput(v.endsAt, zone),
      productIds: v.productIds,
      deliveryModes: v.deliveryModes,
      messageText: v.messageText?.trim() || undefined,
    };
    const saved = await run(
      async () => {
        let s: GroupSale;
        if (sale) {
          s = await groupSaleApi.update(sale.saleId, { ...body, version: sale.version, cardImageUrl: sale.cardImageUrl ?? undefined });
        } else {
          s = await groupSaleApi.create(body);
          // 拼图或上传失败时草稿已经存下，转到这一期，免得再点保存又新建一期
          put(s);
          nav(`/growth/group-sales/${s.saleId}`, { replace: true });
        }
        put(s);
        if (!s.cardImageUrl || s.cardStale) {
          const cardImageUrl = await groupSaleApi.uploadCard(await drawCard(s.items[0], symbol));
          s = await groupSaleApi.update(s.saleId, { ...body, version: s.version, cardImageUrl });
        }
        return s;
      },
      t("已保存"),
      t("保存失败"),
    );
    return saved;
  };

  const addGroup = async (s: GroupSale) => {
    const ok = await run(() => groupSaleApi.addChannel(s.saleId, groupName.trim()), t("已添加"), t("添加失败"));
    if (ok) setGroupName("");
  };

  if (!isNew && !sale) return <Card>{detail.isError ? <Empty description={t("没有找到这期群选")} /> : <Spin />}</Card>;
  const readOnly = !canEdit || sale?.status === "ENDED";
  const missing = (sale?.items ?? []).filter((i) => !i.available);

  return (
    <Card
      title={
        <Space>
          {isNew ? t("新建群选") : sale?.title}
          {sale ? <Tag color={groupSaleStatusColor(sale.status)}>{groupSaleStatus(sale.status)}</Tag> : null}
        </Space>
      }
      extra={
        <Space>
          <Button onClick={() => nav("/growth/group-sales")}>{t("返回")}</Button>
          {!readOnly ? (
            <Button loading={busy} onClick={() => void save()}>
              {t("保存")}
            </Button>
          ) : null}
          {!readOnly && sale?.status === "DRAFT" ? (
            <Popconfirm
              title={t("发布后群友打开卡片就能下单，确定发布？")}
              onConfirm={() => run(() => groupSaleApi.publish(sale.saleId, sale.version), t("已发布"), t("发布失败"))}
            >
              <Button type="primary" disabled={busy}>
                {t("发布")}
              </Button>
            </Popconfirm>
          ) : null}
          {!readOnly && sale?.status === "PUBLISHED" ? (
            <Popconfirm
              title={t("结束后不能恢复，群里的卡片还能打开但不能下单。确定结束？")}
              onConfirm={() => run(() => groupSaleApi.end(sale.saleId, sale.version), t("已结束"), t("操作失败"))}
            >
              <Button danger disabled={busy}>
                {t("提前结束")}
              </Button>
            </Popconfirm>
          ) : null}
        </Space>
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {sale && !readOnly && sale.cardStale ? (
          <Alert type="warning" showIcon message={t("商品或价格变了，卡片图上的价格可能不对。点“保存”会重新生成，再把新卡片发到群里。")} />
        ) : null}
        {missing.length > 0 && sale?.status !== "ENDED" ? (
          <Alert type="warning" showIcon message={t("这些商品下架或没货了，群友买不了：{{names}}", { names: missing.map((i) => i.title).join(t("、")) })} />
        ) : null}
        <Row gutter={24}>
          <Col xs={24} lg={14}>
            <Form form={form} layout="vertical" disabled={readOnly || busy} initialValues={{ deliveryModes: ["PICKUP", "EXPRESS"] }}>
              <Form.Item name="title" label={t("标题")} extra={t("显示在群里的卡片上方。")} rules={[{ required: true, whitespace: true, message: t("请填写标题") }]}>
                <Input maxLength={60} placeholder={t("例如：桌面收纳盒 3 个装，¥19.90")} />
              </Form.Item>
              <Form.Item name="endsAt" label={t("截止时间（{{zone}}）", { zone: zone === "Asia/Shanghai" ? t("北京时间") : zone })} rules={[{ required: true, message: t("请选择截止时间") }]}>
                <Input type="datetime-local" style={{ width: 240 }} />
              </Form.Item>
              <Form.Item
                name="productIds"
                label={t("商品（最多 {{max}} 件，价格用商品现价）", { max: MAX_ITEMS })}
                extra={t("第一件是主推：卡片只放它，页面上直接展开图文介绍。其余的显示在“一起带走”，可以不选；同名群里其他没截止的群选商品会自动接在后面。")}
                rules={[
                  { required: true, type: "array", min: 1, max: MAX_ITEMS, message: t("请选择 1–{{max}} 件商品", { max: MAX_ITEMS }) },
                ]}
              >
                <ProductScopeSelect />
              </Form.Item>
              <Form.Item
                name="deliveryModes"
                label={t("配送方式")}
                extra={t("多选时由买家自己挑，页面先选好到店自提。自提和即时配送要门店有库存；即时配送还要门店开着，并且买家在配送范围内。")}
                rules={[{ required: true, type: "array", min: 1, message: t("请至少选一种配送方式") }]}
              >
                <Checkbox.Group
                  options={[
                    { value: "PICKUP", label: t("到店自提") },
                    { value: "EXPRESS", label: t("快递") },
                    { value: "INSTANT", label: t("即时配送") },
                  ]}
                />
              </Form.Item>
              <Form.Item name="messageText" label={t("群消息文案（可不填）")} extra={t("发卡片时一起发到群里的文字，小程序不会自动发送。")}>
                <Input.TextArea maxLength={500} rows={4} showCount />
              </Form.Item>
            </Form>
          </Col>
          <Col xs={24} lg={10}>
            <Typography.Paragraph strong>{t("卡片图")}</Typography.Paragraph>
            {sale?.cardImageUrl ? (
              <Image src={sale.cardImageUrl} alt={t("卡片图")} width="100%" style={{ maxWidth: 400 }} />
            ) : (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t("保存后自动生成")} />
            )}
          </Col>
        </Row>
        {sale ? (
          <>
            <Typography.Title level={5}>{t("微信群")}</Typography.Title>
            <Typography.Text type="secondary">
              {t("一个群加一条，才能分开看效果。用手机微信扫这个群的小程序码打开页面，再从右上角转发到对应的群。")}
            </Typography.Text>
            {!readOnly ? (
              <Space.Compact style={{ maxWidth: 400 }}>
                <Input aria-label={t("群名称")} placeholder={t("群名称，只在后台显示")} maxLength={40} value={groupName} onChange={(e) => setGroupName(e.target.value)} />
                <Button loading={busy} disabled={!groupName.trim()} onClick={() => void addGroup(sale)}>
                  {t("添加群")}
                </Button>
              </Space.Compact>
            ) : null}
            <Table<GroupSaleChannel>
              size="middle"
              rowKey="channelId"
              pagination={false}
              scroll={{ x: "max-content" }}
              dataSource={sale.channels}
              columns={[
                { title: t("群名称"), dataIndex: "name" },
                { title: t("打开次数"), dataIndex: ["stats", "opens"] },
                { title: t("付款订单"), dataIndex: ["stats", "orders"] },
                { title: t("成交金额（已减退款）"), key: "sales", render: (_, c) => currencyPrefix(c.stats.currency) + c.stats.sales },
                {
                  title: t("操作"),
                  key: "op",
                  render: (_, c) => (
                    <Button type="link" size="small" onClick={() => setQrFor(c)}>
                      {t("小程序码")}
                    </Button>
                  ),
                },
              ]}
            />
            {qrFor ? <QrModal sale={sale} channel={qrFor} onClose={() => setQrFor(null)} /> : null}
          </>
        ) : null}
      </Space>
    </Card>
  );
}

function QrModal({ sale, channel, onClose }: { sale: GroupSale; channel: GroupSaleChannel; onClose: () => void }) {
  const [env, setEnv] = useState("release");
  const qr = useQuery({
    queryKey: ["group-sale-qr", channel.channelId, env],
    queryFn: () => groupSaleApi.qrCode(sale.saleId, channel.channelId, env),
    meta: { silentError: true },
  });
  return (
    <Modal open title={t("小程序码：{{name}}", { name: channel.name })} footer={null} onCancel={onClose}>
      <Space direction="vertical" align="center" style={{ width: "100%" }}>
        <Select
          aria-label={t("小程序版本")}
          value={env}
          onChange={setEnv}
          style={{ width: 160 }}
          options={[
            { value: "release", label: t("正式版") },
            { value: "trial", label: t("体验版") },
          ]}
        />
        {qr.isFetching ? <Spin /> : null}
        {qr.isError ? <Alert type="error" showIcon message={errorMessage(qr.error, t("取小程序码失败"))} /> : null}
        {qr.data ? <Image preview={false} width={280} alt={t("小程序码")} src={`data:image/jpeg;base64,${qr.data.imageBase64}`} /> : null}
        {sale.status === "DRAFT" ? <Typography.Text type="warning">{t("还没发布，现在扫码打不开这期群选。")}</Typography.Text> : null}
      </Space>
    </Modal>
  );
}
