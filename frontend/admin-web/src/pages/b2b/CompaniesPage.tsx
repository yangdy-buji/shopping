import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Button, Card, Checkbox, Input, Space, Table } from "antd";
import { Link, useSearchParams } from "react-router";
import { t } from "../../i18n";
import { LoadError } from "./LoadError";
import { WebsiteLink } from "./WebsiteLink";
import { time } from "./b2bApi";
import { COMPANY_LIMITS, companyApi, companyFilterOf, companyUrlParams, type CompanyFilter, type CompanyItem } from "./companyApi";

const SIZE = 20;

/** 采购商公司列表（权限 b2b:opportunity 或 b2b:opportunity-lead；业务员只有自己可见商机涉及的公司）。筛选以地址栏为准。 */
export function CompaniesPage() {
  const [params, setParams] = useSearchParams();
  const filter = companyFilterOf(params);
  const change = (patch: Partial<CompanyFilter>) => setParams(companyUrlParams({ ...filter, page: 1, ...patch }));
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["b2b-companies", companyUrlParams(filter).toString()],
    queryFn: () => companyApi.list(filter, SIZE),
    placeholderData: keepPreviousData,
    staleTime: 0,
  });
  return (
    <Card title={t("采购商")}>
      <Space wrap align="center" style={{ marginBottom: 16 }}>
        <Input.Search
          key={`kw-${filter.keyword ?? ""}`}
          allowClear
          aria-label={t("公司名")}
          placeholder={t("公司名包含")}
          defaultValue={filter.keyword}
          onSearch={(v) => change({ keyword: v.trim() || undefined })}
          style={{ width: 260 }}
          maxLength={COMPANY_LIMITS.name}
        />
        <Input.Search
          key={`mk-${filter.market ?? ""}`}
          allowClear
          aria-label={t("国家 / 市场")}
          placeholder={t("国家 / 市场（开头匹配）")}
          defaultValue={filter.market}
          onSearch={(v) => change({ market: v.trim() || undefined })}
          style={{ width: 200 }}
          maxLength={COMPANY_LIMITS.market}
        />
        <Checkbox checked={filter.openOnly} onChange={(e) => change({ openOnly: e.target.checked })}>
          {t("有进行中的商机")}
        </Checkbox>
        <Checkbox checked={filter.mine} onChange={(e) => change({ mine: e.target.checked })}>
          {t("有我负责的商机")}
        </Checkbox>
        {companyUrlParams({ ...filter, page: 1 }).size > 0 && <Button onClick={() => setParams(new URLSearchParams())}>{t("清空筛选")}</Button>}
      </Space>
      {list.isError && <LoadError error={list.error} onRetry={() => void list.refetch()} />}
      <Table<CompanyItem>
        rowKey="companyId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        loading={list.isPending}
        dataSource={list.data?.items ?? []}
        scroll={{ x: "max-content", y: "calc(100vh - 354px)" }}
        locale={{ emptyText: list.isError ? " " : t("没有符合条件的采购商") }}
        pagination={{ current: filter.page, pageSize: SIZE, total: list.data?.total ?? 0, showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }), onChange: (page) => change({ page }) }}
        columns={[
          { title: t("公司"), render: (_, r) => <Link to={`/b2b/companies/${r.companyId}`}>{r.name || "—"}</Link> },
          { title: t("国家 / 市场"), dataIndex: "market", render: (v?: string) => v || "—" },
          { title: t("网站"), render: (_, r) => <WebsiteLink url={r.website} /> },
          {
            title: t("规模备注"),
            dataIndex: "scaleNote",
            render: (v?: string) => (v ? <div style={{ maxWidth: 260, whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{v}</div> : "—"),
          },
          { title: t("联系人"), dataIndex: "contactCount", align: "right" },
          { title: t("商机"), dataIndex: "opportunityCount", align: "right" },
          { title: t("最近往来"), dataIndex: "lastActivityAt", render: time },
        ]}
      />
    </Card>
  );
}
