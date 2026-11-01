// Conventional Commits（工程与交付规范 §3）：feat、fix、refactor、test、chore、docs 等；主题可用中文
export default {
  extends: ["@commitlint/config-conventional"],
  rules: {
    "subject-case": [0],
    "header-max-length": [2, "always", 100],
    // 正文多为中文长句，不按行宽限制
    "body-max-line-length": [0],
    "footer-max-line-length": [0],
  },
};
