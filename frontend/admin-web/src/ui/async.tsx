import { Button as AntButton, Form as AntForm, Modal as AntModal } from "antd";
import type { ButtonProps, FormProps, ModalProps } from "antd";
import { createContext, useContext, useRef, useState, type ComponentType, type MouseEvent } from "react";

/**
 * 提交中自动转圈（全局 review，变更 iteration-5 #861）：原先后台约 140 处提交按钮 / 弹窗确定没有加载态，接口慢时看不出在提交、
 * 可以连点重复提交。页面把 antd 的 Button / Modal / Form 换成这里的同名组件即可：处理函数返回 Promise 时，到它结束前
 * 按钮（弹窗确定、表单的提交按钮）显示加载并不可再点。显式传了 loading / confirmLoading 的以页面传的为准。
 * 处理函数里的错误照旧由页面自己提示；这里只等它结束，不吞也不重复提示。
 */

function isThenable(v: unknown): v is PromiseLike<unknown> {
  return typeof v === "object" && v !== null && typeof (v as { then?: unknown }).then === "function";
}

/** 跑一个可能返回 Promise 的处理函数，期间 busy 为 true；busy 期间再调用直接忽略（防连点）。 */
function useBusy() {
  const [busy, setBusy] = useState(false);
  const running = useRef(false);
  const run = (result: unknown) => {
    if (!isThenable(result)) return;
    running.current = true;
    setBusy(true);
    const done = () => {
      running.current = false;
      setBusy(false);
    };
    result.then(done, done);
  };
  return { busy, running, run };
}

const FormBusy = createContext(false);
// antd Form 是带静态成员的泛型组件，直接透传 children（可能是渲染函数）时类型推断不出来，这里按普通组件用
const PlainForm = AntForm as unknown as ComponentType<FormProps>;

export type AsyncButtonProps = Omit<ButtonProps, "onClick"> & { onClick?: (e: MouseEvent<HTMLElement>) => unknown };

/** 同 antd Button；onClick 返回 Promise 时自动加载。表单内的提交按钮跟随表单 onFinish 的进度。 */
export function Button({ onClick, loading, ...rest }: AsyncButtonProps) {
  const { busy, running, run } = useBusy();
  const formBusy = useContext(FormBusy);
  const auto = busy || (rest.htmlType === "submit" && formBusy);
  return (
    <AntButton
      {...rest}
      loading={loading ?? auto}
      onClick={
        onClick
          ? (e) => {
              if (running.current) return;
              run(onClick(e));
            }
          : undefined
      }
    />
  );
}
Button.Group = AntButton.Group;

export type AsyncModalProps = Omit<ModalProps, "onOk"> & { onOk?: (e: MouseEvent<HTMLButtonElement>) => unknown };

/** 同 antd Modal；onOk 返回 Promise 时确定按钮自动加载。静态方法（confirm 等）照用 antd 的。 */
function AsyncModal({ onOk, confirmLoading, ...rest }: AsyncModalProps) {
  const { busy, running, run } = useBusy();
  return (
    <AntModal
      {...rest}
      confirmLoading={confirmLoading ?? busy}
      onOk={
        onOk
          ? (e) => {
              if (running.current) return;
              run(onOk(e));
            }
          : undefined
      }
    />
  );
}
export const Modal = Object.assign(AsyncModal, {
  confirm: AntModal.confirm,
  info: AntModal.info,
  success: AntModal.success,
  error: AntModal.error,
  warning: AntModal.warning,
  warn: AntModal.warn,
  useModal: AntModal.useModal,
  destroyAll: AntModal.destroyAll,
  config: AntModal.config,
});

// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type AsyncFormProps<V = any> = Omit<FormProps<V>, "onFinish"> & { onFinish?: (values: V) => unknown };

/** 同 antd Form；onFinish 返回 Promise 时，表单里本模块的提交按钮（htmlType="submit"）自动加载、不可重复提交。 */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
function AsyncForm<V = any>({ onFinish, ...rest }: AsyncFormProps<V>) {
  const { busy, running, run } = useBusy();
  return (
    <FormBusy.Provider value={busy}>
      <PlainForm
        {...(rest as FormProps)}
        onFinish={
          onFinish
            ? (values: V) => {
                if (running.current) return;
                run(onFinish(values));
              }
            : undefined
        }
      />
    </FormBusy.Provider>
  );
}
export const Form = Object.assign(AsyncForm, {
  Item: AntForm.Item,
  List: AntForm.List,
  ErrorList: AntForm.ErrorList,
  Provider: AntForm.Provider,
  useForm: AntForm.useForm,
  useFormInstance: AntForm.useFormInstance,
  useWatch: AntForm.useWatch,
});
