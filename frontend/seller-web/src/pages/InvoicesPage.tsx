import { useQuery } from "@tanstack/react-query";
import { Alert, Descriptions, Flex, Input, Modal, Segmented, Space, Upload } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { sellerApi, uploadInvoice, type S } from "../api";
import { t } from "../i18n";
import { Button } from "../ui/async";
import { money, PageTable, PageTitle, Status, time, useSubmit } from "../ui/common";
import { pageOf, pageParam, useUrlState } from "../ui/useUrlState";

type Invoice = S["SellerInvoiceJson"];
const STATUS: Record<string, { text: string; tone?: "todo" | "ok" }> = {
  PENDING: { text: t("等买家确认收货") },
  ISSUING: { text: t("待开票"), tone: "todo" },
  RED_MANUAL: { text: t("待开红字发票"), tone: "todo" },
  ISSUED: { text: t("已开具"), tone: "ok" },
  CANCELED: { text: t("无需开票") },
};

/** 买家的开票申请（中国站入驻商家，iteration-5 #1073）：商家在自己的开票系统开好后，登记号码并上传 PDF。 */
export function InvoicesPage() {
  const [s, set] = useUrlState<"view" | "orderNo" | "page">({ view: undefined, orderNo: undefined, page: undefined });
  const all = s.view === "all" || !!s.orderNo;
  const page = pageOf(s.page);
  const [open, setOpen] = useState<Invoice>();
  const q = useQuery({ queryKey: ["invoices", all, s.orderNo, page], queryFn: () => sellerApi.invoices({ todo: !all, orderNo: s.orderNo, page }) });
  return (
    <>
      <PageTitle>{t("开票")}</PageTitle>
      <Flex gap={8} wrap style={{ marginBottom: 16 }}>
        <Segmented
          aria-label={t("状态")}
          value={all ? "all" : "todo"}
          onChange={(v) => set({ view: v === "all" ? "all" : undefined, orderNo: undefined, page: undefined })}
          options={[
            { value: "todo", label: t("待处理") },
            { value: "all", label: t("全部") },
          ]}
        />
        <Input.Search placeholder={t("订单号")} allowClear defaultValue={s.orderNo} style={{ width: 280 }} onSearch={(v) => set({ orderNo: v.trim() || undefined, page: undefined })} />
      </Flex>
      <PageTable<Invoice>
        rowKey="orderNo"
        query={q}
        page={page}
        onPage={(p) => set({ page: pageParam(p) })}
        columns={[
          { title: t("订单号"), dataIndex: "orderNo", render: (v) => <Link to={`/orders/${v}`}>{v}</Link> },
          { title: t("状态"), dataIndex: "status", render: (v) => <Status text={STATUS[v]?.text ?? v} tone={STATUS[v]?.tone} /> },
          { title: t("抬头"), dataIndex: ["title", "name"] },
          { title: t("金额"), align: "right", render: (_, r) => money(r.task?.amount ?? r.issued?.amount) },
          { title: t("发票号码"), dataIndex: ["issued", "invoiceNo"], render: (v) => v ?? "—" },
          { title: t("申请时间"), dataIndex: "requestedAt", render: (v) => time(v) },
          {
            title: t("操作"),
            render: (_, r) =>
              r.task ? (
                <Button size="small" type="primary" onClick={() => setOpen(r)}>
                  {r.task.red ? t("登记红字发票") : t("登记发票")}
                </Button>
              ) : r.issued ? (
                <Space>
                  {r.issued.fileUrl && (
                    <a href={r.issued.fileUrl} target="_blank" rel="noopener noreferrer">
                      {t("查看")}
                    </a>
                  )}
                  <Button size="small" onClick={() => setOpen(r)}>
                    {t("更正")}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      {open && <InvoiceModal invoice={open} onClose={() => setOpen(undefined)} />}
    </>
  );
}

function InvoiceModal({ invoice, onClose }: { invoice: Invoice; onClose: () => void }) {
  const submit = useSubmit();
  const { title, task, issued } = invoice;
  const red = !!task?.red;
  const [no, setNo] = useState(task ? "" : (issued?.invoiceNo ?? ""));
  const [file, setFile] = useState<File>();
  const [busy, setBusy] = useState(false);
  const recordNo = task?.recordNo ?? issued?.recordNo ?? "";
  const save = async () => {
    setBusy(true);
    const ok = await submit(async () => {
      if (red) return sellerApi.redInvoice(recordNo, { redInvoiceNo: no.trim() });
      return sellerApi.issueInvoice(recordNo, { invoiceNo: no.trim(), fileKey: await uploadInvoice(file!) });
    }, t("已保存"));
    setBusy(false);
    if (ok) onClose();
  };
  const rows: [string, string | null | undefined][] = [
    [t("类型"), title?.special ? t("增值税专用发票") : title?.company ? t("普通发票（单位）") : t("普通发票（个人）")],
    [t("抬头"), title?.name],
    [t("纳税人识别号"), title?.taxNo],
    [t("注册地址"), title?.address],
    [t("注册电话"), title?.phone],
    [t("开户银行"), title?.bankName],
    [t("银行账号"), title?.bankAccount],
    [t("接收邮箱"), title?.email],
    [t("价税合计"), money(task?.amount ?? issued?.amount)],
    [t("原发票号码"), red ? issued?.invoiceNo : undefined],
  ];
  return (
    <Modal
      open
      width={640}
      title={red ? t("登记红字发票") : task ? t("登记发票") : t("更正发票")}
      okText={t("保存")}
      onOk={save}
      confirmLoading={busy}
      okButtonProps={{ disabled: !no.trim() || (!red && !file) }}
      onCancel={onClose}
    >
      <Flex vertical gap={16}>
        <Alert
          type="info"
          title={
            red
              ? t("买家退了款或改了抬头。请先在你的开票系统把原发票全额红冲，再填红字发票号码；还有要开的金额时，会出现一条新的待开票。")
              : t("请在你的开票系统按下面的内容开具，再填发票号码并上传 PDF。买家可以在订单里下载。")
          }
        />
        <Descriptions size="small" column={1} bordered items={rows.filter(([, v]) => v).map(([label, v]) => ({ key: label, label, children: v }))} />
        {!!task?.lines?.length && (
          <ul style={{ margin: 0, paddingInlineStart: 20 }}>
            {task.lines.map((l, i) => (
              <li key={i}>
                {l.name} × {l.quantity} · {money(l.amount)}
              </li>
            ))}
          </ul>
        )}
        <Input aria-label={red ? t("红字发票号码") : t("发票号码")} placeholder={red ? t("红字发票号码") : t("发票号码")} maxLength={32} value={no} onChange={(e) => setNo(e.target.value)} />
        {!red && (
          <Upload accept="application/pdf" maxCount={1} beforeUpload={(f) => (setFile(f), false)} onRemove={() => setFile(undefined)}>
            <Button disabled={false}>{t("选择发票 PDF")}</Button>
          </Upload>
        )}
      </Flex>
    </Modal>
  );
}
