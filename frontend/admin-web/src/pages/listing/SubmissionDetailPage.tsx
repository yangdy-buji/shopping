import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { App, Card, Col, Descriptions, Form, Input, InputNumber, Modal, Result, Row, Select, Space, Table, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { Link, useParams } from "react-router";
import { adminApi, type ListingIssue } from "../../api";
import { useStaffSession } from "../../session";
import { CLIENT, IssueTable, MarkdownSource, StatusTag } from "./listing";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const REVIEW_CODES = ["REVIEW_CONTENT_MISMATCH", "REVIEW_BRAND_AUTH_REQUIRED", "REVIEW_IP_RISK", "REVIEW_DUPLICATE_PRODUCT", "REVIEW_OTHER"];
const SECTIONS = ["Title", "Key Features", "Description", "Specifications", "In the Box", "Sources"];

interface RejectForm {
  code: string;
  kind: "FRONTMATTER" | "SECTION";
  path?: string;
  section?: string;
  line?: number;
  message: string;
}

/** 提交详情：问题列表按字段或章节定位，点击问题在原文中高亮对应行；审核中的提交可按字段驳回或通过（product:review）。 */
export function SubmissionDetailPage() {
  const { submissionNo = "" } = useParams();
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const [selected, setSelected] = useState<number>();
  const [rejecting, setRejecting] = useState(false);
  const detail = useQuery({ meta: { silentError: true }, queryKey: ["listing-submission", submissionNo], queryFn: () => adminApi.listingSubmission(submissionNo) });
  const perms = new Set(session.data?.permissions ?? []);
  const canReview = perms.has("*") || perms.has("product:review");
  // 会创建新产品的提交只能在产品审核队列批（后端 approve 对有 productSubmissionId 的提交返回 409，变更 iteration-5 #793）
  const newProduct = !!detail.data?.productSubmissionId;

  if (detail.isError) {
    const e = detail.error as ApiError;
    return <Result status="404" title={t("找不到该提交")} subTitle={e.message} />;
  }
  const d = detail.data;
  const s = d?.submission;
  const issues = s?.issues ?? [];
  const refresh = () => qc.invalidateQueries({ queryKey: ["listing-submission", submissionNo] });
  const fail = (e: unknown) => void message.error(errorMessage(e, t("操作失败")));

  const select = (line?: number) => {
    setSelected(line);
    if (line) document.getElementById(`md-line-${line}`)?.scrollIntoView?.({ block: "center" });
  };

  const reject = async (v: RejectForm) => {
    const issue: ListingIssue = {
      code: v.code,
      severity: "ERROR",
      location: { kind: v.kind, path: v.kind === "FRONTMATTER" ? v.path : undefined, section: v.kind === "SECTION" ? v.section : undefined, line: v.line },
      message: v.message,
    };
    try {
      await adminApi.rejectListing(submissionNo, [issue]);
      setRejecting(false);
      message.success(t("已驳回"));
      refresh();
    } catch (e) {
      fail(e);
    }
  };

  return (
    <Card
      loading={detail.isPending}
      title={
        <Space>
          <span>{t("发品提交")}{" "}{submissionNo}</span>
          <StatusTag status={s?.status} />
        </Space>
      }
      extra={
        canReview && s?.status === "IN_REVIEW" ? (
          <Space>
            {newProduct ? (
              <Typography.Text type="secondary">
                {t("新产品提交请到")}<Link to="/product-reviews">{t("商品审核 → 产品提交")}</Link>{t("审批")}</Typography.Text>
            ) : (
              <Button
                onClick={async () => {
                  try {
                    await adminApi.approveListing(submissionNo);
                    message.success(t("已通过"));
                    refresh();
                  } catch (e) {
                    fail(e);
                  }
                }}
              >
                {t("通过")}</Button>
            )}
            <Button danger onClick={() => setRejecting(true)}>{t("驳回")}</Button>
          </Space>
        ) : null
      }
    >
      <Descriptions size="small" column={3} style={{ marginBottom: 16 }}>
        <Descriptions.Item label={t("款编号")}>{s?.externalRef}</Descriptions.Item>
        <Descriptions.Item label={t("版本")}>{s?.revision}</Descriptions.Item>
        <Descriptions.Item label={t("类目")}>{s?.categoryId}</Descriptions.Item>
        <Descriptions.Item label={t("来源")}>{CLIENT[s?.clientType ?? ""] ?? s?.clientType}{d?.clientId ? `（${d.clientId}）` : ""}</Descriptions.Item>
        <Descriptions.Item label={t("规范版本")}>{d?.specVersion} · {d?.categorySpecEtag}</Descriptions.Item>
        <Descriptions.Item label={t("审核时限")}>
          {d?.reviewDeadlineAt ? formatSiteTime(d.reviewDeadlineAt) : "-"}
          {d?.submission?.status === "IN_REVIEW" && d.reviewDeadlineAt && new Date(d.reviewDeadlineAt) <= new Date() ? (
            <Tag color="red" style={{ marginLeft: 8 }}>{t("已超时")}</Tag>
          ) : null}
        </Descriptions.Item>
        <Descriptions.Item label={t("自动上架意愿")}>{s?.publishIntent ? t("是") : t("否")}</Descriptions.Item>
        <Descriptions.Item label={t("产品提交")}>{d?.productSubmissionId ?? "-"}</Descriptions.Item>
        <Descriptions.Item label={t("提交时间")}>{s?.createdAt ? formatSiteTime(s.createdAt) : ""}</Descriptions.Item>
      </Descriptions>
      <Row gutter={16}>
        <Col xs={24} xl={12}>
          <Typography.Title level={5}>{t("问题（")}{issues.length}）</Typography.Title>
          <IssueTable issues={issues} onSelect={select} />
          <Typography.Title level={5} style={{ marginTop: 16 }}>{t("生成的商品")}</Typography.Title>
          <Table
            size="small"
            rowKey="sellerSku"
            pagination={false}
            dataSource={s?.offers}
            locale={{ emptyText: t("未生成（校验未通过）") }}
            columns={[
              { title: "sellerSku", dataIndex: "sellerSku" },
              { title: "offer", dataIndex: "offerId" },
              { title: t("匹配"), dataIndex: "matchResult", render: (m: string) => (m === "MATCHED" ? t("命中产品库") : t("新产品")) },
              { title: t("offer 状态"), dataIndex: "offerStatus" },
            ]}
          />
        </Col>
        <Col xs={24} xl={12}>
          <Typography.Title level={5}>{t("Markdown 原文")}</Typography.Title>
          <MarkdownSource markdown={d?.markdown ?? ""} issues={issues} selected={selected} />
        </Col>
      </Row>

      <Modal title={t("驳回（须按字段或章节标注）")} open={rejecting} onCancel={() => setRejecting(false)} footer={null} destroyOnHidden>
        <Form<RejectForm> layout="vertical" initialValues={{ code: "REVIEW_CONTENT_MISMATCH", kind: "SECTION", line: selected }} onFinish={reject}>
          <Form.Item name="code" label={t("问题代码")} rules={[{ required: true }]}>
            <Select options={REVIEW_CODES.map((c) => ({ value: c, label: c }))} />
          </Form.Item>
          <Form.Item name="kind" label={t("位置类型")} rules={[{ required: true }]}>
            <Select options={[{ value: "SECTION", label: t("正文章节") }, { value: "FRONTMATTER", label: t("头部字段") }]} />
          </Form.Item>
          <Form.Item noStyle shouldUpdate={(a, b) => a.kind !== b.kind}>
            {({ getFieldValue }) =>
              getFieldValue("kind") === "FRONTMATTER" ? (
                <Form.Item name="path" label={t("字段路径")} rules={[{ required: true }]}>
                  <Input placeholder={t("如 variants[1].gtin")} />
                </Form.Item>
              ) : (
                <Form.Item name="section" label={t("章节")} rules={[{ required: true }]}>
                  <Select options={SECTIONS.map((x) => ({ value: x, label: x }))} />
                </Form.Item>
              )
            }
          </Form.Item>
          <Form.Item name="line" label={t("行号")}>
            <InputNumber min={1} style={{ width: "100%" }} />
          </Form.Item>
          <Form.Item name="message" label={t("说明（英文，会返回给商家的 Agent）")} rules={[{ required: true }]}>
            <Input.TextArea rows={3} />
          </Form.Item>
          <Button type="primary" danger htmlType="submit">{t("确认驳回")}</Button>
        </Form>
      </Modal>
    </Card>
  );
}
