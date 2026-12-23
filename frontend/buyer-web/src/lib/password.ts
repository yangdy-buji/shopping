/** 买家密码规则里浏览器能即时判断的部分，与后端 BuyerPasswordRules 一致（cn-#90）；常见密码与手机号由后端拒绝。 */
export const PASSWORD_MIN = 8;
export const PASSWORD_MAX = 64;

export interface PasswordChecks {
  length: boolean;
  letterAndDigit: boolean;
  /** 只有英文字母、数字和符号，不含空格；空输入算未满足。 */
  characters: boolean;
}

export function checkPassword(password: string): PasswordChecks {
  return {
    length: password.length >= PASSWORD_MIN && password.length <= PASSWORD_MAX,
    letterAndDigit: /[A-Za-z]/.test(password) && /[0-9]/.test(password),
    characters: /^[\x21-\x7e]+$/.test(password),
  };
}

export function isPasswordAcceptable(password: string): boolean {
  return Object.values(checkPassword(password)).every(Boolean);
}
