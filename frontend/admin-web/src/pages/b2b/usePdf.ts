import { errorMessage } from "@yuanyuan/api-client";
import { App } from "antd";
import { t } from "../../i18n";
import { openPdf } from "./download";
import { oppApi } from "./opportunityApi";

/** 打开报价 PDF，失败（限流、已删除、网络）给提示。 */
export function usePdf(no: string) {
  const { message } = App.useApp();
  return async (quoteNo: string) => {
    try {
      if (!(await openPdf(oppApi.quotePdfUrl(no, quoteNo)))) message.warning(t("新窗口被浏览器拦截，请允许本站弹出窗口后再试"));
    } catch (e) {
      message.error(errorMessage(e, t("打开 PDF 失败")));
    }
  };
}
