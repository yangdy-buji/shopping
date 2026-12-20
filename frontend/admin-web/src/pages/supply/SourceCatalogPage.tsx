import { currencySymbol, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Descriptions, Drawer, Form, Input, List, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { adminApi, type ListingValidation } from "../../api";
import { label } from "../../dict";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import { locationText } from "../listing/listing";
import { useCloseGuard } from "../../ui/useCloseGuard";
import {
  CHECK_CODE,
  CHECK_RESULT,
  CURATION,
  type ListingCategory,
  type SourceProduct,
  type Supplier,
  supplyApi,
  time,
  useSupplyPerms,
} from "./supplyApi";

const RESULT_COLOR: Record<string, string> = { PASS: "green", WARN: "gold", FAIL: "red" };

/** 选品详情抽屉：变体、自动校验、通过 / 驳回、生成发品草稿并提交到发品协议（只进发品审核，不直接建商品）。 */
function Detail({ id, canManage, onClose, onChanged }: { id: string; canManage: boolean; onClose: () => void; onChanged: () => void }) {
  const { message } = App.useApp();
  const sym = currencySymbol(useChinaSite());
  const product = useQuery({ queryKey: ["supply-product", id], queryFn: () => supplyApi.product(id) });
  const checks = useQuery({ queryKey: ["supply-checks", id], queryFn: () => supplyApi.checks(id) });
  const [rejecting, setRejecting] = useState(false);
  const [note, setNote] = useState("");
  const [categoryQuery, setCategoryQuery] = useState("");
  const [categories, setCategories] = useState<ListingCategory[]>([]);
  const [categoryId, setCategoryId] = useState<string>();
  const [markdown, setMarkdown] = useState("");
  const [validation, setValidation] = useState<ListingValidation | null>(null);
  const [busy, setBusy] = useState(false);
  // 发品草稿手工改过、还没提交到发品审核时，关抽屉先确认（外部 review 2026-12-19）
  const [dirty, setDirty] = useState(false);
  const close = useCloseGuard(dirty, onClose);
  const p = product.data;

  const act = async (fn: () => Promise<unknown>, ok: string) => {
    setBusy(true);
    try {
      await fn();
      message.success(ok);
      onChanged();
      void product.refetch();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };

  const findCategories = async () => {
    try {
      setCategories(await supplyApi.listingCategories(categoryQuery));
    } catch (e) {
      message.error(errorMessage(e, t("加载失败")));
    }
  };

  const draft = async () => {
    if (!categoryId) return;
    try {
      const d = await supplyApi.listingDraft(id, categoryId);
      setMarkdown(d.markdown ?? "");
      setDirty(false);
      setValidation(null);
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  const validate = async () => {
    try {
      setValidation(await adminApi.validateListing(markdown));
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  return (
    <Drawer open width={760} title={p?.title ?? t("货源详情")} onClose={close}>
      {p && (
        <Space direction="vertical" size="middle" style={{ width: "100%" }}>
          <Descriptions size="small" column={2} bordered>
            <Descriptions.Item label={t("外部商品 id")}>{p.extProductId}</Descriptions.Item>
            <Descriptions.Item label={t("选品状态")}>{label(CURATION, p.curationStatus)}</Descriptions.Item>
            <Descriptions.Item label={t("供应商类目")}>{p.extCategoryId ?? "-"}</Descriptions.Item>
            <Descriptions.Item label={t("最近同步")}>{time(p.lastSyncedAt)}</Descriptions.Item>
            {p.curationNote && <Descriptions.Item label={t("驳回说明")}>{p.curationNote}</Descriptions.Item>}
          </Descriptions>
          <Table
            size="small"
            rowKey="sourceVariantId"
            pagination={false}
            dataSource={p.variants ?? []}
            columns={[
              { title: t("外部变体 id"), dataIndex: "extVariantId", render: (v: string) => <code>{v}</code> },
              { title: "SKU", dataIndex: "extSku", render: (v?: string) => v ?? "-" },
              { title: t("成本"), dataIndex: "cost", render: (v?: string) => (v ? `${sym}${v}` : "-") },
              { title: t("重量（克）"), dataIndex: "weightG", render: (v?: number) => v ?? "-" },
              { title: t("尺寸（毫米）"), dataIndex: "dimsMm", render: (v?: string) => v ?? "-" },
              { title: t("状态"), dataIndex: "status" },
            ]}
          />
          <Card size="small" title={t("自动校验")} extra={checks.data && <Tag color={RESULT_COLOR[checks.data.overall ?? ""]}>{label(CHECK_RESULT, checks.data.overall)}</Tag>}>
            <List
              size="small"
              loading={checks.isPending}
              dataSource={checks.data?.checks ?? []}
              renderItem={(c) => (
                <List.Item>
                  <Space>
                    <Tag color={RESULT_COLOR[c.result ?? ""]}>{label(CHECK_RESULT, c.result)}</Tag>
                    {label(CHECK_CODE, c.code)}
                    <Typography.Text type="secondary">{c.detail}</Typography.Text>
                  </Space>
                </List.Item>
              )}
            />
          </Card>
          {canManage && p.curationStatus === "CANDIDATE" && (
            <Space>
              <Button type="primary" loading={busy} onClick={() => act(() => supplyApi.approve(id), t("已通过"))}>
                {t("通过")}
              </Button>
              <Button danger onClick={() => setRejecting(true)}>
                {t("驳回")}
              </Button>
            </Space>
          )}
          {canManage && p.curationStatus === "APPROVED" && (
            <Card size="small" title={t("生成发品草稿")}>
              <Typography.Paragraph type="secondary">
                {t("草稿按平台类目模板填好标题、变体、重量尺寸；品牌、图片、卖点由你补全后提交到发品审核，不在这里直接建商品。")}
              </Typography.Paragraph>
              <Space wrap>
                <Input placeholder={t("搜索平台类目")} value={categoryQuery} onChange={(e) => setCategoryQuery(e.target.value)} onPressEnter={findCategories} style={{ width: 200 }} />
                <Button onClick={findCategories}>{t("搜索类目")}</Button>
                <Select
                  placeholder={t("选择平台类目")}
                  style={{ width: 260 }}
                  value={categoryId}
                  onChange={setCategoryId}
                  options={categories.map((c) => ({ value: c.categoryId, label: c.path }))}
                />
                <Button disabled={!categoryId} onClick={draft}>
                  {t("生成草稿")}
                </Button>
              </Space>
              {markdown && (
                <Space direction="vertical" style={{ width: "100%", marginTop: 12 }}>
                  <Input.TextArea aria-label={t("发品草稿")} value={markdown} onChange={(e) => { setMarkdown(e.target.value); setDirty(true); }} autoSize={{ minRows: 12, maxRows: 30 }} />
                  {validation && (
                    <Alert
                      type={validation.passed ? "success" : "warning"}
                      showIcon
                      message={validation.passed ? t("校验通过") : t("校验未通过")}
                      description={(validation.issues ?? []).map((i, n) => (
                        <div key={n}>
                          {locationText(i)}：{i.message}
                        </div>
                      ))}
                    />
                  )}
                  <Space>
                    <Button onClick={validate}>{t("校验")}</Button>
                    <Button
                      type="primary"
                      loading={busy}
                      onClick={() =>
                        act(async () => {
                          const r = await supplyApi.listingSubmit(id, markdown);
                          setDirty(false);
                          message.info(`${t("发品提交")} ${r.submissionNo}：${r.status}`);
                        }, t("已提交"))
                      }
                    >
                      {t("提交到发品审核")}
                    </Button>
                  </Space>
                </Space>
              )}
            </Card>
          )}
        </Space>
      )}
      <Modal
        open={rejecting}
        title={t("驳回")}
        okText={t("确定")}
        cancelText={t("取消")}
        okButtonProps={{ disabled: !note.trim() }}
        onOk={() => act(() => supplyApi.reject(id, note.trim()), t("已驳回")).then(() => setRejecting(false))}
        onCancel={() => setRejecting(false)}
      >
        <Input.TextArea aria-label={t("驳回说明")} value={note} onChange={(e) => setNote(e.target.value)} />
      </Modal>
    </Drawer>
  );
}

/**
 * 供应链 / 货源选品（平台 SPI 计划 S8 步骤 2）：按选品状态看货源；维护权限可登记货源（人工供应商没有目录接口）、经供应商目录搜索并加入候选
 * （提示单次消耗与 24 小时缓存）、看自动校验后通过或驳回、生成发品草稿提交到发品审核。
 */
export function SourceCatalogPage() {
  const { message } = App.useApp();
  const sym = currencySymbol(useChinaSite());
  const qc = useQueryClient();
  const { canManage } = useSupplyPerms();
  const [status, setStatus] = useState("CANDIDATE");
  const [supplierId, setSupplierId] = useState<string>();
  const [detail, setDetail] = useState<string | null>(null);
  const [registering, setRegistering] = useState(false);
  const [searching, setSearching] = useState(false);
  const [form] = Form.useForm();
  const [searchForm] = Form.useForm();
  const [registerDirty, setRegisterDirty] = useState(false);
  const endRegistering = () => {
    setRegisterDirty(false);
    setRegistering(false);
  };
  const closeRegistering = useCloseGuard(registerDirty, endRegistering);
  const [results, setResults] = useState<Awaited<ReturnType<typeof supplyApi.search>> | null>(null);
  const suppliers = useQuery({ queryKey: ["supply-suppliers"], queryFn: supplyApi.suppliers });
  const list = useQuery({ meta: { silentError: true }, queryKey: ["supply-sources", status, supplierId], queryFn: () => supplyApi.sourceProducts({ supplierId, curationStatus: status }) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["supply-sources"] });
  const supplierOptions = (suppliers.data ?? []).map((s: Supplier) => ({ value: s.supplierId!, label: s.name }));

  const register = async () => {
    const v = await form.validateFields();
    try {
      await supplyApi.importSourceProduct({
        supplierId: v.supplierId,
        extProductId: v.extProductId,
        title: v.title,
        extCategoryId: v.extCategoryId,
        variants: (v.variants ?? []).map((x: { extVariantId: string; extSku?: string; cost?: string }) => ({ extVariantId: x.extVariantId, extSku: x.extSku, cost: x.cost })),
      });
      message.success(t("已登记"));
      endRegistering();
      form.resetFields();
      void refresh();
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };

  const search = async () => {
    const v = await searchForm.validateFields();
    try {
      setResults(await supplyApi.search({ supplierId: v.supplierId, keyword: v.keyword, categoryId: v.categoryId }));
    } catch (e) {
      message.error(errorMessage(e, t("搜索失败")));
    }
  };

  const addCandidate = async (extProductId: string) => {
    try {
      await supplyApi.importFromCatalog(searchForm.getFieldValue("supplierId"), extProductId);
      message.success(t("已加入候选"));
      void refresh();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  const table = (
    <Table<SourceProduct>
      rowKey="sourceProductId"
      size="small"
      loading={list.isPending}
      dataSource={list.data ?? []}
      scroll={{ x: true }}
      columns={[
        { title: t("标题"), dataIndex: "title" },
        { title: t("外部商品 id"), dataIndex: "extProductId", render: (v: string) => <code>{v}</code> },
        { title: t("供应商"), dataIndex: "supplierId", render: (v: string) => supplierOptions.find((o) => o.value === v)?.label ?? v },
        { title: t("变体数"), dataIndex: "variants", render: (v: unknown[] = []) => v.length },
        { title: t("选品状态"), dataIndex: "curationStatus", render: (v: string) => label(CURATION, v) },
        {
          title: t("操作"),
          key: "op",
          render: (_: unknown, p) => (
            <Button size="small" onClick={() => setDetail(p.sourceProductId!)}>
              {t("详情")}
            </Button>
          ),
        },
      ]}
    />
  );

  return (
    <Card
      title={t("货源选品")}
      extra={
        canManage && (
          <Space>
            <Button onClick={() => setSearching(true)}>{t("目录搜索")}</Button>
            <Button type="primary" onClick={() => setRegistering(true)}>
              {t("登记货源")}
            </Button>
          </Space>
        )
      }
    >
      <FeatureOffNotice
        type="info"
        items={[
          { flags: ["supply.enabled"], message: t("供应链未开启（开关 supply.enabled）：可以先登记货源、选品与提交发品，开启前不会向供应商下单") },
        ]}
      />
      <Space style={{ marginBottom: 12 }}>
        <Select allowClear placeholder={t("全部供应商")} style={{ width: 220 }} value={supplierId} onChange={setSupplierId} options={supplierOptions} />
      </Space>
      {list.error && <Alert type="error" showIcon message={errorMessage(list.error, t("加载失败"))} />}
      <Tabs activeKey={status} onChange={setStatus} items={Object.entries(CURATION).map(([key, l]) => ({ key, label: l, children: table }))} />
      {detail && <Detail id={detail} canManage={canManage} onClose={() => setDetail(null)} onChanged={() => void refresh()} />}
      <Modal open={registering} title={t("登记货源")} okText={t("保存")} cancelText={t("取消")} onOk={register} onCancel={closeRegistering} destroyOnHidden width={720}>
        <Typography.Paragraph type="secondary">{t("没有目录接口的供应商（人工供应商）在这里登记货源与成本，登记后为候选。")}</Typography.Paragraph>
        <Form form={form} layout="vertical" preserve={false} initialValues={{ variants: [{}] }} onValuesChange={() => setRegisterDirty(true)}>
          <Form.Item label={t("供应商")} name="supplierId" rules={[{ required: true, message: t("请选择供应商") }]}>
            <Select options={supplierOptions} />
          </Form.Item>
          <Form.Item label={t("外部商品 id")} name="extProductId" rules={[{ required: true, message: t("请填写外部商品 id") }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("标题")} name="title" rules={[{ required: true, message: t("请填写标题") }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("供应商类目")} name="extCategoryId">
            <Input />
          </Form.Item>
          <Form.List name="variants">
            {(fields, { add, remove }) => (
              <>
                {fields.map((f) => (
                  <Space key={f.key} align="baseline">
                    <Form.Item name={[f.name, "extVariantId"]} rules={[{ required: true, message: t("请填写变体 id") }]}>
                      <Input placeholder={t("外部变体 id")} />
                    </Form.Item>
                    <Form.Item name={[f.name, "extSku"]}>
                      <Input placeholder="SKU" />
                    </Form.Item>
                    <Form.Item name={[f.name, "cost"]} rules={[{ required: true, pattern: /^\d{1,16}(\.\d{1,2})?$/, message: t("金额最多两位小数") }]}>
                      <Input placeholder={t("成本 USD")} />
                    </Form.Item>
                    {fields.length > 1 && <Button onClick={() => remove(f.name)}>{t("删除")}</Button>}
                  </Space>
                ))}
                <Button onClick={() => add({})}>{t("添加变体")}</Button>
              </>
            )}
          </Form.List>
        </Form>
      </Modal>
      <Modal open={searching} title={t("目录搜索")} footer={null} onCancel={() => setSearching(false)} width={820} destroyOnHidden>
        <Alert type="info" showIcon message={t("每次搜索消耗供应商的调用额度（如 CJ 一次 50 分）；同一查询 24 小时内取缓存，不再消耗。")} style={{ marginBottom: 12 }} />
        <Form form={searchForm} layout="inline" onFinish={search}>
          <Form.Item name="supplierId" rules={[{ required: true, message: t("请选择供应商") }]}>
            <Select placeholder={t("供应商")} style={{ width: 180 }} options={supplierOptions} />
          </Form.Item>
          <Form.Item name="keyword">
            <Input placeholder={t("关键词")} />
          </Form.Item>
          <Form.Item name="categoryId">
            <Input placeholder={t("供应商类目")} />
          </Form.Item>
          <Button htmlType="submit" type="primary">
            {t("搜索")}
          </Button>
        </Form>
        {results && (
          <>
            <Typography.Paragraph type="secondary" style={{ marginTop: 12 }}>
              {results.cached ? t("结果来自缓存，未消耗额度") : t("本次搜索已消耗额度")}
            </Typography.Paragraph>
            <Table
              size="small"
              rowKey="extProductId"
              pagination={false}
              dataSource={results.items ?? []}
              columns={[
                { title: t("标题"), dataIndex: "title" },
                { title: t("最低成本"), dataIndex: "minCost", render: (v?: string) => (v ? `${sym}${v}` : "-") },
                { title: t("变体数"), dataIndex: "variantCount" },
                {
                  title: t("操作"),
                  key: "op",
                  render: (_: unknown, r) =>
                    r.imported ? <Tag>{t("已登记")}</Tag> : <Button size="small" onClick={() => addCandidate(r.extProductId!)}>{t("加入候选")}</Button>,
                },
              ]}
            />
          </>
        )}
      </Modal>
    </Card>
  );
}
