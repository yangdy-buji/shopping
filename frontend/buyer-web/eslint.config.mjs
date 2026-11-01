import next from "eslint-config-next";

const config = [
  ...next,
  { ignores: [".next/**", "playwright-report/**", "test-results/**", "coverage/**"] },
];

export default config;
