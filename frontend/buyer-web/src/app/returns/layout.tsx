import { ScopedMessages } from "@/i18n/scoped-messages";

/** /returns 下客户端组件的文案（i18n/scopes.ts ROUTE_NAMESPACES）。 */
export default function Layout({ children }: { children: React.ReactNode }) {
  return <ScopedMessages route="returns">{children}</ScopedMessages>;
}
