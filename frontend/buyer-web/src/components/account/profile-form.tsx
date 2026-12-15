"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { accountApi, type Profile } from "@/lib/account";
import { notifySessionChanged } from "@/lib/session";
import { useTranslations } from "next-intl";

/** 与后端 BuyerProfileRules 相同的上限（按字符计）；后端仍做完整校验（空白合并、不可见字符）。 */
export const NAME_MAX = 50;

/**
 * 账户资料（买家端 #19“资料”；变更 iteration-5 #705）：显示名（昵称），页头与评价作者名都用它。保存后广播会话变化，页头立即换名。
 * 一期没有头像上传；手机号只读显示脱敏值（phoneMasked）。
 */
export function ProfileForm() {
  const tg = useTranslations("common");
  const t = useTranslations("account.profile");
  const [profile, setProfile] = useState<Profile>();
  const [name, setName] = useState("");
  const [loadFailed, setLoadFailed] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [saved, setSaved] = useState(false);

  useEffect(() => {
    accountApi
      .profile()
      .then((p) => {
        setProfile(p);
        setName(p.nickname ?? "");
      })
      .catch(() => setLoadFailed(true));
  }, []);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setSaved(false);
    const trimmed = name.trim();
    if (!trimmed) return setError(t("nameRequired"));
    if ([...trimmed].length > NAME_MAX) return setError(t("nameTooLong"));
    setBusy(true);
    setError(undefined);
    try {
      const p = await accountApi.updateProfile(trimmed);
      setProfile(p);
      setName(p.nickname ?? "");
      setSaved(true);
      notifySessionChanged();
    } catch (err) {
      setError(errorMessage(err, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  if (loadFailed) return <p className="text-sm text-ink-muted">{t("loadError")}</p>;
  if (!profile) return null;
  return (
    <form onSubmit={submit} className="max-w-md space-y-3" noValidate>
      {/* 只有手机号的买家（中国站）没有邮箱：显示脱敏手机号，不显示空的“邮箱:”（cn-trial 复测 #26） */}
      {profile.email && (
        <p className="text-sm">
          <span className="text-ink-muted">{t("email")}: </span>
          {profile.email}
        </p>
      )}
      {profile.phoneMasked && (
        <p className="text-sm">
          <span className="text-ink-muted">{t("phone")}: </span>
          {profile.phoneMasked}
        </p>
      )}
      <TextField
        label={t("nameLabel")}
        hint={t("nameHint")}
        name="nickname"
        autoComplete="nickname"
        value={name}
        error={error}
        onChange={(e) => {
          setName(e.target.value);
          setSaved(false);
        }}
      />
      <Button type="submit" disabled={busy}>
        {t("save")}
      </Button>
      <p role="status" className="text-sm text-brand-700">
        {saved ? t("saved") : ""}
      </p>
    </form>
  );
}
