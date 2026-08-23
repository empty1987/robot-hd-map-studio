// 根 ESLint flat config:所有 TS 包/应用共享的基础规则。
import js from "@eslint/js";
import tseslint from "typescript-eslint";
import reactHooks from "eslint-plugin-react-hooks";
import { reactRefresh } from "eslint-plugin-react-refresh";
import globals from "globals";

export default tseslint.config(
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    ignores: [
      "**/dist/**",
      "**/node_modules/**",
      "**/generated/**",
      "**/target/**",
      ".claude/**",
    ],
  },
  {
    rules: {
      "@typescript-eslint/no-unused-vars": [
        "error",
        { argsIgnorePattern: "^_" },
      ],
      "@typescript-eslint/no-explicit-any": "error",
    },
  },
  {
    // Node 脚本(.mjs)需要 node 全局变量,否则 console 等会被误判为 no-undef。
    files: ["**/*.mjs"],
    languageOptions: {
      globals: globals.node,
    },
  },
  {
    ...reactHooks.configs.flat.recommended,
    files: ["apps/studio-web/**/*.{ts,tsx}"],
  },
  {
    ...reactRefresh.configs.vite(),
    files: ["apps/studio-web/**/*.{ts,tsx}"],
  },
);
