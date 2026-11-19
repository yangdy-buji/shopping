"use client";

import { useEffect, useId, useState } from "react";
import { useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { SURVEY_ANSWERS, surveyApi, type SurveyAnswer } from "@/lib/source-survey";

const OTHER_MAX = 200;

/**
 * 支付成功页“你从哪里知道我们的？”（引流页「来源归因」5，平台 SPI 计划 K3）：可跳过的单选题；后端回答不该展示（开关关闭、已答过、
 * 未支付、非本人）或查询失败时不渲染。提交或跳过后本页不再显示（提交后留一行致谢）。不用 role=status，避免与支付结果的状态区重名。
 */
export function SourceSurvey({ orderNo }: { orderNo: string }) {
  const t = useTranslations("trade.sourceSurvey");
  const [show, setShow] = useState(false);
  const [choice, setChoice] = useState<SurveyAnswer | null>(null);
  const [other, setOther] = useState("");
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const [thanked, setThanked] = useState(false);
  const otherId = useId();

  useEffect(() => {
    let cancelled = false;
    surveyApi.status(orderNo).then(
      (s) => !cancelled && setShow(!!s.show),
      () => !cancelled && setShow(false),
    );
    return () => {
      cancelled = true;
    };
  }, [orderNo]);

  const send = async (answer: SurveyAnswer) => {
    setBusy(true);
    setFailed(false);
    try {
      await surveyApi.answer(orderNo, answer, answer === "OTHER" ? other.trim() : undefined);
      setThanked(answer !== "SKIPPED");
      setShow(false);
    } catch (e) {
      // 已答过（别的标签页答了）也收起；其他错误留在原处可重试
      if ((e as { code?: string })?.code === "ANA_SURVEY_ANSWERED") setShow(false);
      else setFailed(true);
    } finally {
      setBusy(false);
    }
  };

  if (thanked) return <p className="text-sm text-ink-muted">{t("thanks")}</p>;
  if (!show) return null;
  return (
    <form
      className="space-y-3 rounded-lg border border-line p-4"
      onSubmit={(e) => {
        e.preventDefault();
        if (choice) void send(choice);
      }}
    >
      <fieldset className="space-y-2">
        <legend className="font-medium">{t("question")}</legend>
        <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
          {SURVEY_ANSWERS.map((a) => (
            <label key={a} className="flex min-h-11 items-center gap-2 text-sm">
              <input type="radio" name="source" value={a} checked={choice === a} onChange={() => setChoice(a)} />
              {t(`answers.${a}`)}
            </label>
          ))}
        </div>
        {choice === "OTHER" && (
          <div className="text-sm">
            <label htmlFor={otherId} className="mb-1 block">
              {t("otherLabel")}
            </label>
            <input
              id={otherId}
              type="text"
              className="w-full rounded border border-line-strong px-3 py-2"
              maxLength={OTHER_MAX}
              value={other}
              aria-describedby={`${otherId}-hint`}
              onChange={(e) => setOther(e.target.value)}
            />
            <p id={`${otherId}-hint`} className="mt-1 text-xs text-ink-muted">
              {t("otherHint")}
            </p>
          </div>
        )}
      </fieldset>
      {failed && (
        <p role="alert" className="text-sm text-danger-600">
          {t("failed")}
        </p>
      )}
      <div className="flex gap-2">
        <Button type="submit" disabled={!choice || busy} loading={busy && !!choice}>
          {t("submit")}
        </Button>
        <Button type="button" variant="ghost" disabled={busy} onClick={() => void send("SKIPPED")}>
          {t("skip")}
        </Button>
      </div>
    </form>
  );
}
