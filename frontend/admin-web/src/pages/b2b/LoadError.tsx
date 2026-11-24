import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Button } from "antd";
import { t } from "../../i18n";

/** 加载失败：显示后端给的原因和重试按钮（不一直转圈，也不把失败当成“没有数据”）。 */
export function LoadError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <Alert
      type="error"
      showIcon
      style={{ marginBottom: 12 }}
      message={t("加载失败")}
      description={errorMessage(error, t("网络或服务异常，请重试"))}
      action={
        <Button size="small" onClick={onRetry}>
          {t("重试")}
        </Button>
      }
    />
  );
}
