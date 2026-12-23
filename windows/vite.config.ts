// Сборка интерфейса. Файл не проверяется tsc (в tsconfig только src):
// ему нужны типы Node, а самому интерфейсу — нет.
import { fileURLToPath } from "node:url";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

const page = (name: string) => fileURLToPath(new URL(name, import.meta.url));

// Три страницы: выдвижная панель, главное окно и окно напоминания.
export default defineConfig({
  plugins: [react()],
  clearScreen: false,
  server: { port: 1420, strictPort: true },
  envPrefix: ["VITE_", "TAURI_ENV_"],
  build: {
    // WebView2 на Windows 11 — свежий Chromium.
    target: "chrome120",
    sourcemap: false,
    rolldownOptions: {
      input: {
        panel: page("./index.html"),
        main: page("./main.html"),
        reminder: page("./reminder.html"),
      },
    },
  },
  test: {
    environment: "node",
    // scripts — проверки для сборки в GitHub Actions (подпись обновления).
    include: ["src/**/*.test.ts", "scripts/**/*.test.mjs"],
  },
});
