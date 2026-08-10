// 根 ESLint flat config:所有 TS 包/应用共享的基础规则。
import js from "@eslint/js";
import tseslint from "typescript-eslint";
import reactHooks from "eslint-plugin-react-hooks";
import { reactRefresh } from "eslint-plugin-react-refresh";

export default tseslint.config(
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    ignores: [
      "**/dist/**",
      "**/node_modules/**",
      "**/generated/**",
      "**/target/**",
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
    ...reactHooks.configs.flat.recommended,
    files: ["apps/studio-web/**/*.{ts,tsx}"],
  },
  {
    ...reactRefresh.configs.vite(),
    files: ["apps/studio-web/**/*.{ts,tsx}"],
  },
);
