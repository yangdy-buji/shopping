import { App } from "antd";
import { t } from "../../i18n";

/** 抽屉关闭（右上角、遮罩、Esc 都走它）：有未保存输入时先确认，避免误关丢内容。 */
export function useCloseGuard(dirty: boolean, onClose: () => void) {
  const { modal } = App.useApp();
  return () => {
    if (!dirty) return onClose();
    modal.confirm({
      title: t("有未保存的修改，确定放弃？"),
      content: t("关闭后已输入的内容会丢失。"),
      okText: t("放弃修改"),
      cancelText: t("继续编辑"),
      okButtonProps: { danger: true },
      onOk: onClose,
    });
  };
}
