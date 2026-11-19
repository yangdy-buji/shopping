import { request, newIdempotencyKey, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type SourceSurveyStatus = S["SourceSurveyResponse"];

/** 选项顺序即展示顺序（引流页「来源归因」5：平台列表 + 朋友推荐 + 其他）；SKIPPED 由“跳过”按钮提交。 */
export const SURVEY_ANSWERS = ["PINTEREST", "INSTAGRAM", "FACEBOOK", "TIKTOK", "GOOGLE", "FRIEND", "OTHER"] as const;
export type SurveyAnswer = (typeof SURVEY_ANSWERS)[number] | "SKIPPED";

const path = (orderNo: string) => `/api/buyer/v1/orders/${encodeURIComponent(orderNo)}/source-survey`;

/** 支付后自报来源问卷（平台 SPI 计划 K3）：一个父单只问一次，用父单下第一个子单号查询与作答。 */
export const surveyApi = {
  status: (orderNo: string) => request<SourceSurveyStatus>(path(orderNo)),
  answer: (orderNo: string, answer: SurveyAnswer, otherText?: string) =>
    request<SourceSurveyStatus>(path(orderNo), {
      method: "POST",
      body: { answer, ...(answer === "OTHER" && otherText ? { otherText } : {}) },
      idempotencyKey: newIdempotencyKey(),
    }),
};
