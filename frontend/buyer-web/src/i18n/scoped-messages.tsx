import { NextIntlClientProvider } from "next-intl";
import { getLocale, getMessages } from "next-intl/server";
import { pickMessages, type Messages } from "./messages";
import { GLOBAL_NAMESPACES, ROUTE_NAMESPACES, type ScopedRoute } from "./scopes";

/** 给某个路由的客户端组件下发文案：GLOBAL 加该路由登记的命名空间（嵌套的 Provider 覆盖根布局的那份）。 */
export async function ScopedMessages({ route, children }: { route: ScopedRoute; children: React.ReactNode }) {
  const [locale, messages] = await Promise.all([getLocale(), getMessages()]);
  return (
    <NextIntlClientProvider locale={locale} messages={pickMessages(messages as Messages, [...GLOBAL_NAMESPACES, ...ROUTE_NAMESPACES[route]])}>
      {children}
    </NextIntlClientProvider>
  );
}
