import { useQuery } from "@tanstack/react-query";
import { App, Select } from "antd";
import { Link } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { label, SUBMISSION_STATUS, SUBMISSION_TYPE } from "../labels";
import { Button } from "../ui/async";
import { PageTable, PageTitle, Status, time, useSubmit } from "../ui/common";
import { pageOf, pageParam, useUrlState } from "../ui/useUrlState";

export function SubmissionsPage() {
  const [s, set] = useUrlState<"status" | "page">({ status: undefined, page: undefined });
  const page = pageOf(s.page);
  const q = useQuery({ queryKey: ["submissions", s.status, page], queryFn: () => sellerApi.submissions({ status: s.status, page }) });
  const { modal } = App.useApp();
  const submit = useSubmit();
  return (
    <>
      <PageTitle extra={<Link to="/products">{t("返回商品列表")}</Link>}>{t("提交记录")}</PageTitle>
      <Select
        aria-label={t("状态")}
        allowClear
        placeholder={t("全部状态")}
        style={{ width: 160, marginBottom: 16 }}
        value={s.status}
        onChange={(v?: string) => set({ status: v, page: undefined })}
        options={Object.entries(SUBMISSION_STATUS).map(([value, l]) => ({ value, label: l }))}
      />
      <PageTable<S["SellerSubmissionJson"]>
        rowKey="submissionId"
        query={q}
        page={page}
        onPage={(p) => set({ page: pageParam(p) })}
        columns={[
          { title: t("提交时间"), dataIndex: "createdAt", render: (v) => time(v) },
          { title: t("类型"), dataIndex: "type", render: (v) => label(SUBMISSION_TYPE, v) },
          { title: t("状态"), dataIndex: "status", render: (v) => <Status text={label(SUBMISSION_STATUS, v)} tone={v === "APPROVED" ? "ok" : v === "REJECTED" ? "bad" : v === "PENDING" ? "todo" : undefined} /> },
          { title: t("退回原因"), dataIndex: "reviewNote", render: (v) => v || "—" },
          { title: t("商品"), render: (_, r) => (r.offerIds?.length ? r.offerIds.map((id, i) => <Link key={id} to={`/products/${id}`} style={{ marginInlineEnd: 8 }}>{t("规格 {{n}}", { n: i + 1 })}</Link>) : "—") },
          {
            title: t("操作"),
            render: (_, r) =>
              r.status === "PENDING" && (
                <Button
                  type="link"
                  onClick={() => modal.confirm({ title: t("撤回这次提交？"), content: t("新产品撤回后，对应的草稿商品也会删除。"), okText: t("撤回"), onOk: () => submit(() => sellerApi.withdraw(r.submissionId!), t("已撤回")) })}
                >
                  {t("撤回")}
                </Button>
              ),
          },
        ]}
      />
    </>
  );
}
