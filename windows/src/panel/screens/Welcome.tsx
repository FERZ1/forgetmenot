// Стартовый экран (0.5.1): вход или регистрация прямо при запуске, а не через
// настройки, — так новое устройство подключается за минуту. «Пока без сервера»
// оставляет программу работать самой по себе; подключиться можно позже.

import { useState } from "react";
import { t } from "../../lib/i18n";
import { useApp } from "../App";
import { Segmented } from "../components";
import { IconFlower } from "../icons";
import { LoginForm, type LoginMode } from "./Account";

export function Welcome() {
  const { snap, run } = useApp();
  const [mode, setMode] = useState<LoginMode>("signIn");
  return (
    <div className="welcome">
      <div className="welcome-card">
        <div className="welcome-brand">
          <IconFlower size={28} />
          <span>forgetmenot</span>
        </div>
        <div className="welcome-tagline">{t("welcome_tagline")}</div>
        <div className="hint first">{t("welcome_intro")}</div>
        <Segmented
          options={[t("welcome_sign_in"), t("welcome_sign_up")]}
          selected={mode === "signIn" ? 0 : 1}
          onSelect={(i) => setMode(i === 0 ? "signIn" : "signUp")}
        />
        <LoginForm
          key={mode}
          mode={mode}
          onMode={setMode}
          server={snap.lastServer}
          login={mode === "signIn" ? snap.lastLogin : ""}
          device={snap.defaultDeviceName}
        />
        <div className="welcome-offline">
          <button className="btn wide" onClick={() => run("welcome_skip")}>
            {t("welcome_offline")}
          </button>
          <div className="hint">{t("welcome_offline_hint")}</div>
        </div>
      </div>
    </div>
  );
}
