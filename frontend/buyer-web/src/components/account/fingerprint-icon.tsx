/** 指纹图标；含义由旁边的文字给出，读屏忽略。 */
export function FingerprintIcon({ size = 24 }: { size?: number }) {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" width={size} height={size} fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" className="shrink-0 text-brand-600">
      <path d="M12 11v2.5c0 2.6-.6 5-1.8 7.1" />
      <path d="M8.5 13.2V11a3.5 3.5 0 0 1 7 0v2.6c0 2.5-.4 4.8-1.2 6.9" />
      <path d="M5.2 16.4c.3-1.1.4-2.2.4-3.4v-2a6.4 6.4 0 0 1 12.8 0v2.4c0 1.8-.2 3.5-.6 5.1" />
      <path d="M4 7.2A9.3 9.3 0 0 1 12 2.8c3.4 0 6.4 1.8 8 4.5" />
      <path d="M7.6 17.6c-.2.8-.5 1.5-.9 2.2" />
    </svg>
  );
}
