import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Form, Input, Popconfirm, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { t } from "../../i18n";
import { LoadError } from "./LoadError";
import { b2bApi, time, useAttempt, type B2bRedirect } from "./b2bApi";

const KEY = ["b2b-redirects"];
const PATH_MAX = 255;

/** 与后端 RedirectRules 一致的前置提示（最终以服务端判定为准）：以单个 / 开头、无空白。 */
export function pathProblem(v: string): string | undefined {
  const s = v.trim();
  if (!s) return t("请填写路径");
  if (!s.startsWith("/") || s.startsWith("//")) return t("路径须以单个 / 开头");
  if (/\s/.test(s)) return t("路径不能含空格");
  if (s.length > PATH_MAX) return t("路径最长 {{n}} 个字符", { n: PATH_MAX });
  return undefined;
}

/**
 * B2B 站点跳转（权限 b2b:publish，b2b-#42）：站点上的 301。商品下架时自动写一条旧商品页 → 所属类目页；
 * 商品链接名首次发布后不能改，“改名”= 下架旧商品、发布新商品，再把旧商品页的跳转删掉、手工指向新商品。改动随下一次站点发布生效。
 */
export function RedirectsPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const attempt = useAttempt();
  const q = useQuery({ meta: { silentError: true }, queryKey: KEY, queryFn: b2bApi.redirects });
  const [form] = Form.useForm<{ fromPath: string; toPath: string }>();
  const [busy, setBusy] = useState(false);
  const refresh = () => void qc.invalidateQueries({ queryKey: KEY });

  const add = async (v: { fromPath: string; toPath: string }) => {
    const body = { fromPath: v.fromPath.trim(), toPath: v.toPath.trim() };
    setBusy(true);
    try {
      await attempt("redirect-create", body, (key) => b2bApi.createRedirect(body, key));
      message.success(t("已添加，下一次站点发布后生效"));
      form.resetFields();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
      refresh();
    }
  };

  const remove = async (r: B2bRedirect) => {
    try {
      await b2bApi.deleteRedirect(r.id!);
      message.success(t("已删除，下一次站点发布后生效"));
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      refresh();
    }
  };

  const validator = (_: unknown, v?: string) => {
    const p = pathProblem(v ?? "");
    return p ? Promise.reject(new Error(p)) : Promise.resolve();
  };

  return (
    <Card title={t("站点跳转")} extra={<Link to="/b2b/publish">{t("返回站点发布")}</Link>}>
      <Space orientation="vertical" size="middle" style={{ width: "100%" }}>
        <Typography.Paragraph type="secondary">
          {t("站点上的永久跳转（301）。商品下架时自动把旧商品页（中英文各一条）跳到所属类目；重新上架时自动删掉。跳转不能指向自己、不能成链或成环，来源不能是已上架的商品页。改动随下一次站点发布生效。")}
        </Typography.Paragraph>
        <Form form={form} layout="inline" onFinish={add}>
          <Form.Item name="fromPath" label={t("来源路径")} rules={[{ validator }]}>
            <Input placeholder="/product-old-name" style={{ width: 260 }} />
          </Form.Item>
          <Form.Item name="toPath" label={t("目标路径")} rules={[{ validator }]}>
            <Input placeholder="/product-new-name" style={{ width: 260 }} />
          </Form.Item>
          <Form.Item>
            <Button type="primary" htmlType="submit" loading={busy}>
              {t("添加跳转")}
            </Button>
          </Form.Item>
        </Form>
        {q.isError && <LoadError error={q.error} onRetry={() => void q.refetch()} />}
        <Table<B2bRedirect>
          rowKey="id"
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: "max-content", y: "calc(100vh - 314px)" }}
          loading={q.isPending}
          dataSource={q.data ?? []}
          pagination={{ pageSize: 50, showSizeChanger: true, showTotal: (n) => t("共 {{n}} 条", { n }) }}
          locale={{ emptyText: q.isError ? " " : t("还没有跳转") }}
          columns={[
            {
              title: t("来源路径"),
              dataIndex: "fromPath",
              render: (v: string) => <Typography.Text code>{v}</Typography.Text>,
            },
            {
              title: t("目标路径"),
              dataIndex: "toPath",
              render: (v: string) => <Typography.Text code>{v}</Typography.Text>,
            },
            {
              title: t("来源"),
              dataIndex: "kind",
              render: (v: string) => (v === "AUTO" ? <Tag color="blue">{t("下架自动")}</Tag> : <Tag>{t("手工")}</Tag>),
            },
            {
              title: t("更新时间"),
              dataIndex: "updatedAt",
              render: (v?: string) => time(v),
            },
            {
              title: t("操作"),
              render: (_, r) => (
                <Popconfirm title={t("删除后旧地址会打不开（404），确定？")} okText={t("确认")} cancelText={t("取消")} onConfirm={() => remove(r)}>
                  <Button
                    size="small"
                    danger
                    aria-label={t("删除 {{path}} 的跳转", {
                      path: r.fromPath ?? "",
                    })}
                  >
                    {t("删除")}
                  </Button>
                </Popconfirm>
              ),
            },
          ]}
        />
      </Space>
    </Card>
  );
}
