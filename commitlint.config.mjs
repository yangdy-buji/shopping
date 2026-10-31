// Conventional Commits（工程与交付规范 §3）：feat、fix、refactor、test、chore、docs 等；主题可用中文
export default {
  extends: ["@commitlint/config-conventional"],
  rules: {
    "subject-case": [0],
    "header-max-length": [2, "always", 100],
  },
};
