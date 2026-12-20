import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Modal } from "antd";
import { Button } from "../../ui/async";
import { type ReactNode, useState } from "react";
import { t } from "../../i18n";
import { CONFLICT_TEXT, isConflict } from "./b2bApi";
import { isGone } from "./opportunityApi";
import { useCloseGuard, useUnloadGuard } from "../../ui/useCloseGuard";

type Failure = { kind: "conflict" | "gone" | "other"; text: string };

export interface ActionModalProps {
  title: string;
  okText: string;
  danger?: boolean;
  /** 还不能提交（必填没填等）。 */
  disabled?: boolean;
  /** 有未保存输入：关闭前确认，商机看不到时也不直接跳走。 */
  dirty?: boolean;
  /** 打开时的版本；冲突后点“刷新”换成最新的。 */
  version?: number;
  /** 提交；抛错由这里统一提示。 */
  run: (version: number) => Promise<unknown>;
  onDone: () => void;
  onClose: () => void;
  /** 商机看不到了（被领走、转走）：回列表。 */
  onGone: () => void;
  /** 取最新详情，返回新版本号（取不到抛错）；不给则冲突时显示后端文案，可直接再提交。 */
  reload?: () => Promise<number | undefined>;
  /** 有未保存输入时看不到了的提示；缺省说的是商机。 */
  goneText?: string;
  /** 404 可能不是当前商机没了（如合并填错商机号）：先重新取当前商机，仍在就显示这句。 */
  notFoundText?: string;
  children: ReactNode;
}

/**
 * 商机动作弹窗的外壳：409 冲突保留输入、可刷新后再提交；404 回列表；其余（422 等）显示后端文案。
 * 版本号取打开时的，后台刷新来了新版本也不静默替换。
 */
export function ActionModal(p: ActionModalProps) {
  const { message } = App.useApp();
  const [version, setVersion] = useState(p.version ?? 0);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<Failure>();
  const close = useCloseGuard(!!p.dirty, () => {
    // 提交被拒过说明页面内容可能旧了：关掉时顺带取最新（取不到由页面自己提示）
    if (failure) void p.reload?.().catch(() => undefined);
    p.onClose();
  });

  useUnloadGuard(!!p.dirty);

  const gone = () => {
    if (p.dirty) setFailure({ kind: "gone", text: p.goneText ?? t("这条商机已不可见（可能被领取或转走），需要的内容请先复制。") });
    else p.onGone();
  };

  /** 404 可能是填的对象不存在，也可能是当前商机已看不到：重新取一次当前商机来分辨。 */
  const currentGone = async () => {
    try {
      await p.reload?.();
      return false;
    } catch (e) {
      return isGone(e);
    }
  };

  const submit = async () => {
    setBusy(true);
    setFailure(undefined);
    try {
      await p.run(version);
    } catch (e) {
      if (isConflict(e) && p.reload) setFailure({ kind: "conflict", text: CONFLICT_TEXT() });
      else if (isGone(e) && !p.notFoundText) gone();
      else if (isGone(e) && (await currentGone())) gone();
      else setFailure({ kind: "other", text: isGone(e) ? p.notFoundText! : errorMessage(e, t("操作失败")) });
      return;
    } finally {
      setBusy(false);
    }
    p.onDone();
  };

  const refresh = async () => {
    setBusy(true);
    try {
      const v = await p.reload?.();
      if (v === undefined) return;
      setVersion(v);
      setFailure(undefined);
      message.info(t("已载入最新内容，请核对后再提交"));
    } catch (e) {
      if (isGone(e)) gone();
      else message.error(errorMessage(e, t("刷新失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      open
      destroyOnHidden
      title={p.title}
      okText={p.okText}
      cancelText={t("取消")}
      okButtonProps={{ danger: p.danger, disabled: p.disabled || failure?.kind === "conflict" || failure?.kind === "gone" }}
      confirmLoading={busy}
      onOk={submit}
      onCancel={() => !busy && close()}
    >
      {failure && (
        <Alert
          type={failure.kind === "other" ? "error" : "warning"}
          showIcon
          style={{ marginBottom: 12 }}
          message={failure.text}
          action={
            failure.kind === "conflict" && p.reload ? (
              <Button size="small" onClick={refresh}>
                {t("刷新")}
              </Button>
            ) : failure.kind === "gone" ? (
              <Button size="small" onClick={p.onGone}>
                {t("返回列表")}
              </Button>
            ) : undefined
          }
        />
      )}
      {p.children}
    </Modal>
  );
}
