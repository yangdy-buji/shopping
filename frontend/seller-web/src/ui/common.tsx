import { useQueryClient } from "@tanstack/react-query";
import { errorMessage, formatMoney } from "@yuanyuan/api-client";
import { App, Flex, Table, Tag, type TableProps } from "antd";
import type { ReactNode } from "react";
import type { Money, Page } from "../api";
import i18n, { t } from "../i18n";
import { formatSiteTime, type SiteTimeKind } from "../siteTime";

export function PageTitle({ children, extra }: { children: ReactNode; extra?: ReactNode }) {
  return (
    <Flex justify="space-between" align="center" wrap gap={8} style={{ marginBottom: 16 }}>
      <h1 className="page-title" style={{ margin: 0 }}>
        {children}
      </h1>
      {extra}
    </Flex>
  );
}

export const money = (m?: Money | null): string => (m?.amount && m.currency ? formatMoney({ amount: m.amount, currency: m.currency }, i18n.language) : "—");

export const time = (v?: string | null, kind?: SiteTimeKind): string => (v ? formatSiteTime(v, undefined, kind) : "—");

/** 状态标签：需要商家处理的醒目，其余中性。 */
export function Status({ text, tone }: { text: string; tone?: "todo" | "ok" | "bad" }) {
  return <Tag color={tone === "todo" ? "orange" : tone === "ok" ? "green" : tone === "bad" ? "red" : undefined}>{text}</Tag>;
}

export function Thumb({ src }: { src?: string | null }) {
  return src ? <img className="thumb" src={src} alt="" loading="lazy" /> : <span className="thumb" style={{ display: "inline-block" }} />;
}

/** 服务端分页的表格。 */
export function PageTable<T extends object>({
  query,
  page,
  onPage,
  ...rest
}: Omit<TableProps<T>, "dataSource" | "loading" | "pagination"> & {
  query: { data?: Page<T>; isFetching: boolean };
  page: number;
  onPage: (page: number) => void;
}) {
  return (
    <Table<T>
      size="middle"
      scroll={{ x: "max-content" }}
      {...rest}
      dataSource={query.data?.items ?? []}
      loading={query.isFetching}
      pagination={{ current: page, pageSize: 20, total: query.data?.total ?? 0, showSizeChanger: false, hideOnSinglePage: true, onChange: onPage }}
    />
  );
}

/**
 * 提交一次操作：成功后提示并让页面数据重新加载，失败时提示后端给的原因。返回结果；失败返回 undefined，
 * 调用方据此决定要不要关弹窗。
 */
export function useSubmit() {
  const { message } = App.useApp();
  const client = useQueryClient();
  return async <T,>(work: () => Promise<T>, done?: string): Promise<{ value: T } | undefined> => {
    try {
      const value = await work();
      if (done) message.success(done);
      await client.invalidateQueries();
      return { value };
    } catch (e) {
      message.error(errorMessage(e, t("操作失败，请重试")));
      return undefined;
    }
  };
}

/** 金额、数量输入的校验规则（与后端一致，提交前先挡住明显的错误）。 */
export const amountRule = { pattern: /^\d{1,9}(\.\d{1,2})?$/, message: t("请填写正确的金额，最多两位小数") };
export const countRule = { pattern: /^\d{1,7}$/, message: t("请填写整数") };
export const required = { required: true, whitespace: true, message: t("必填") };
export const requiredValue = { required: true, message: t("必填") };
