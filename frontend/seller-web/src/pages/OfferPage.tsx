import { useQuery } from "@tanstack/react-query";
import { Alert, Card, Col, Descriptions, Flex, Input, Result, Row, Skeleton } from "antd";
import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { useChinaSite, useSession } from "../session";
import { Button, Form, Modal } from "../ui/async";
import { money, PageTitle, Thumb, useSubmit } from "../ui/common";
import { ImageUpload } from "../ui/ImageUpload";
import { PriceModal, StockModal } from "../ui/OfferModals";
import { cleanTerms, TermsFields, termsOf, type Terms } from "../ui/TermsFields";
import { OfferStatusTags, useOfferBatch } from "./OffersPage";

type Offer = S["SellerOfferDetailJson"];

export function OfferPage() {
  const { offerId = "" } = useParams();
  const q = useQuery({ queryKey: ["offer", offerId], queryFn: () => sellerApi.offer(offerId), meta: { silentError: true } });
  const [open, setOpen] = useState<"price" | "stock" | "suggest">();
  const batch = useOfferBatch();
  const navigate = useNavigate();
  const suspended = useSession().data?.sellerStatus === "SUSPENDED";
  if (q.isPending) return <Skeleton active />;
  if (!q.data) return <Result status="404" title={t("找不到这个商品")} extra={<Link to="/products">{t("返回商品列表")}</Link>} />;
  const o = q.data;
  const on = o.status === "ON_SHELF";
  const blockers = o.blockers ?? [];
  return (
    <>
      <PageTitle
        extra={
          <Flex gap={8} wrap>
            {on ? (
              <Button onClick={() => batch("off-shelf", [o], t("已下架"))}>{t("下架")}</Button>
            ) : (
              <Button type="primary" disabled={!!blockers.length || suspended} onClick={() => batch("on-shelf", [o], t("已上架"))}>{t("上架")}</Button>
            )}
            {!on && <Button onClick={async () => { if (await batch("delete", [o], t("已删除"))) navigate("/products"); }}>{t("删除")}</Button>}
          </Flex>
        }
      >
        {o.title ?? o.sellerSku ?? t("未命名")}
      </PageTitle>
      {!on && blockers.length > 0 && (
        <Alert type="info" showIcon style={{ marginBottom: 16 }} title={o.productId ? t("完成下面几项就能上架") : t("通过后就可以设置售价和库存")} description={<ul style={{ margin: 0, paddingInlineStart: 20 }}>{blockers.map((b) => <li key={`${b.code}${b.field}`}>{b.message}</li>)}</ul>} />
      )}
      {(o.banReason || (o.reviewStatus === "REJECTED" && o.reviewNote)) && <Alert type="error" showIcon style={{ marginBottom: 16 }} title={o.banReason ?? o.reviewNote} />}
      <Row gutter={[16, 16]}>
        <Col xs={24} xl={12}>
          <Card>
            <Flex gap={24} wrap>
              <Thumb src={o.mainImage} />
              <Descriptions
                style={{ flex: 1, minWidth: 280 }}
                column={{ xs: 1, md: 2 }}
                items={[
                  { key: "status", label: t("状态"), children: <OfferStatusTags o={o} /> },
                  { key: "variants", label: t("规格"), children: o.variants?.join(" / ") || "—" },
                  { key: "price", label: t("售价"), children: <Flex gap={8} align="center">{money(o.price)}{o.productId && <Button size="small" onClick={() => setOpen("price")}>{t("修改售价")}</Button>}</Flex> },
                  { key: "stock", label: t("可售库存"), children: <Flex gap={8} align="center">{o.stock?.available ?? "0"}{o.productId && <Button size="small" onClick={() => setOpen("stock")}>{t("修改库存")}</Button>}</Flex> },
                ]}
              />
            </Flex>
            {o.productId && <Button style={{ marginTop: 16 }} onClick={() => setOpen("suggest")}>{t("修改产品资料")}</Button>}
          </Card>
        </Col>
        <Col xs={24} xl={12}>
          <Card title={t("销售设置")}>
            <TermsForm key={o.version} offer={o} />
          </Card>
        </Col>
      </Row>
      {open === "price" && <PriceModal offerId={offerId} current={o.price} onClose={() => setOpen(undefined)} />}
      {open === "stock" && <StockModal offerId={offerId} stock={o.stock} onClose={() => setOpen(undefined)} />}
      {open === "suggest" && <SuggestModal offer={o} onClose={() => setOpen(undefined)} />}
    </>
  );
}

function TermsForm({ offer }: { offer: Offer }) {
  const submit = useSubmit();
  const china = useChinaSite();
  return (
    <Form<{ sellerSku?: string; terms: Terms }>
      layout="vertical"
      initialValues={{ sellerSku: offer.sellerSku, terms: termsOf(offer.terms, china) }}
      onFinish={(v: { sellerSku?: string; terms: Terms }) => submit(() => sellerApi.updateOffer(offer.offerId!, { ...v, terms: cleanTerms(v.terms), version: offer.version }), t("已保存，只影响之后的订单"))}
    >
      <Form.Item name="sellerSku" label={t("商家货号")} extra={t("你自己仓里用的编号，买家看不到")}>
        <Input maxLength={64} style={{ maxWidth: 320 }} />
      </Form.Item>
      <TermsFields />
      <Button type="primary" htmlType="submit">
        {t("保存")}
      </Button>
    </Form>
  );
}

/** 产品资料是共享的：商家只能提修改建议，平台审核后生效。 */
function SuggestModal({ offer, onClose }: { offer: Offer; onClose: () => void }) {
  const [form] = Form.useForm<{ title?: string; images?: string[]; description?: string; weight?: string }>();
  const submit = useSubmit();
  const china = useChinaSite();
  const save = async () => {
    const v = form.getFieldsValue();
    const body = { title: v.title === offer.title ? undefined : v.title, mainImage: v.images?.[0], description: v.description, weight: v.weight };
    if (await submit(() => sellerApi.suggest(offer.productId!, body), t("已提交，平台审核后生效"))) onClose();
  };
  return (
    <Modal open title={t("修改产品资料")} okText={t("提交审核")} onOk={save} onCancel={onClose}>
      <p className="muted">{t("只填要改的内容。平台审核后生效，审核期间商品照常销售。")}</p>
      <Form form={form} layout="vertical" initialValues={{ title: offer.title }}>
        <Form.Item name="title" label={t("商品名称")}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="images" label={t("新的主图")}>
          <ImageUpload max={1} />
        </Form.Item>
        <Form.Item name="description" label={t("新的商品描述")}>
          <Input.TextArea rows={5} maxLength={5000} />
        </Form.Item>
        <Form.Item name="weight" label={china ? t("含包装重量（千克）") : t("含包装重量（磅）")}>
          <Input inputMode="decimal" style={{ width: 160 }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
