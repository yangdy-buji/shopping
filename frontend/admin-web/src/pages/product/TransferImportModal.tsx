import { errorMessage } from "@yuanyuan/api-client";
import { useQuery } from "@tanstack/react-query";
import { Alert, App, Button, Form, InputNumber, Modal, Space, Tag, TreeSelect, Typography } from "antd";
import { useState } from "react";
import { catalogApi, libraryApi, type TransferDocument } from "../../api";
import { t } from "../../i18n";
import { leafTreeData } from "./CategoriesPage";

type Result = Awaited<ReturnType<typeof libraryApi.importTransfer>>;

/** 导出产品：下载 product-transfer/v1 的 JSON 文件（不带价格、库存）。 */
export async function downloadTransfer(productId: string) {
  const doc = await libraryApi.exportTransfer(productId);
  const url = URL.createObjectURL(new Blob([JSON.stringify(doc, null, 2)], { type: "application/json" }));
  const a = document.createElement("a");
  a.href = url;
  a.download = `product-${productId}.json`;
  a.click();
  URL.revokeObjectURL(url);
}

/** 导入产品（中国站 §5.11 第 1 条）：选导出文件 → 选本站类目（按来源类目推荐）→ 填包装尺寸 → 生成待审核的发品提交（草稿，不带价格库存）。 */
export function TransferImportModal({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { message } = App.useApp();
  const [doc, setDoc] = useState<TransferDocument>();
  const [hints, setHints] = useState<{ categoryId?: string; path?: string }[]>([]);
  const [result, setResult] = useState<Result>();
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm<{ categoryId: string; l?: number; w?: number; h?: number }>();
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories, enabled: open });

  const close = () => {
    setDoc(undefined);
    setHints([]);
    setResult(undefined);
    form.resetFields();
    onClose();
  };

  const pick = async (file?: File) => {
    if (!file) return;
    try {
      const parsed = JSON.parse(await file.text()) as TransferDocument;
      if (parsed?.format !== "product-transfer/v1") {
        void message.error(t("不是商品导出文件"));
        return;
      }
      setDoc(parsed);
      setResult(undefined);
      const found = await libraryApi.suggestTransferCategories(parsed);
      setHints(found);
      if (found[0]?.categoryId) form.setFieldValue("categoryId", found[0].categoryId);
      const dims = parsed.packageDimsIn;
      if (dims?.length === 3) form.setFieldsValue({ l: Number(dims[0]), w: Number(dims[1]), h: Number(dims[2]) });
    } catch (e) {
      void message.error(errorMessage(e, t("文件读取失败")));
    }
  };

  const submit = async (v: { categoryId: string; l?: number; w?: number; h?: number }) => {
    if (!doc) return;
    setBusy(true);
    try {
      const dims = v.l && v.w && v.h ? [v.l, v.w, v.h] : undefined;
      setResult(await libraryApi.importTransfer({ document: doc, categoryId: v.categoryId, packageDimsIn: dims }));
    } catch (e) {
      void message.error(errorMessage(e, t("导入失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title={t("导入产品")} open={open} onCancel={close} footer={null} destroyOnHidden width={640}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <input
          type="file"
          accept="application/json,.json"
          aria-label={t("导出文件")}
          onChange={(e) => void pick(e.target.files?.[0])}
        />
        {doc && (
          <Typography.Text>
            {doc.title}（{doc.sourceSite} #{doc.sourceProductId}，{(doc.categoryPath ?? []).join(" > ")}）
          </Typography.Text>
        )}
        {doc && (
          <Form form={form} layout="vertical" name="transfer-import" onFinish={submit}>
            <Form.Item name="categoryId" label={t("本站类目")} rules={[{ required: true }]}>
              <TreeSelect treeData={leafTreeData(categories.data ?? [])} showSearch treeNodeFilterProp="title" />
            </Form.Item>
            {hints.length > 0 && (
              <Space wrap style={{ marginBottom: 12 }}>
                {t("推荐")}：
                {hints.map((h) => (
                  <Tag key={h.categoryId} style={{ cursor: "pointer" }} onClick={() => form.setFieldValue("categoryId", h.categoryId)}>
                    {h.path}
                  </Tag>
                ))}
              </Space>
            )}
            <Space>
              <Form.Item name="l" label={t("包装长（英寸）")}><InputNumber min={0.1} /></Form.Item>
              <Form.Item name="w" label={t("包装宽（英寸）")}><InputNumber min={0.1} /></Form.Item>
              <Form.Item name="h" label={t("包装高（英寸）")}><InputNumber min={0.1} /></Form.Item>
            </Space>
            <Button type="primary" htmlType="submit" loading={busy}>{t("导入为待审核草稿")}</Button>
          </Form>
        )}
        {result && (
          <Alert
            type={result.status === "VALIDATION_FAILED" ? "warning" : "success"}
            message={t("发品提交 {{no}}（修订 {{revision}}）：{{status}}", {
              no: result.submissionNo,
              revision: result.revision,
              status: result.status,
            })}
            description={
              <>
                {(result.issues ?? []).map((i, n) => (
                  <div key={n}>{i.path ? `${i.path}: ` : ""}{i.message}</div>
                ))}
                {(result.droppedAttributes ?? []).length > 0 && (
                  <div>{t("本站类目没有、未带过来的属性：{{codes}}", { codes: result.droppedAttributes!.join(", ") })}</div>
                )}
              </>
            }
          />
        )}
      </Space>
    </Modal>
  );
}
