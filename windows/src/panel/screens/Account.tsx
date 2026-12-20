// Сервер: вход и регистрация с этого компьютера, состояние синхронизации,
// устройства и выход. Без входа компьютер работает сам по себе.

import { useEffect, useState } from "react";
import { call, errorText } from "../../lib/backend";
import * as F from "../../lib/format";
import { plural, t } from "../../lib/i18n";
import type { Account as AccountState, LoginProblem, RemoteDevice } from "../../lib/types";
import { useApp } from "../App";
import { Confirm, ConflictsBanner, SyncIndicator, TopBar, serverHost, syncStatusText } from "../components";

const problemText: Record<LoginProblem, Parameters<typeof t>[0]> = {
  wrongPassword: "login_wrong_password",
  tooManyAttempts: "login_too_many",
  busy: "login_busy",
  noConnection: "login_no_connection",
  server: "login_server_error",
  badServer: "account_bad_server",
  fillAll: "account_fill_all",
  loginTaken: "registration_login_taken",
  registrationClosed: "registration_closed",
  badInput: "registration_bad_input",
  badLogin: "registration_bad_login",
  shortPassword: "registration_short_password",
  passwordMismatch: "registration_password_mismatch",
};

export type LoginMode = "signIn" | "signUp";

/** Вход или регистрация (0.5.1). Пароль живёт только в этом поле, пока открыт экран. */
export function LoginForm({
  server: initialServer,
  login: initialLogin,
  device: initialDevice,
  mode = "signIn",
  onMode,
}: {
  server: string;
  login: string;
  device: string;
  mode?: LoginMode;
  /** Ссылка «Нет учётной записи? / Уже есть?» — переключить вид. */
  onMode?: (mode: LoginMode) => void;
}) {
  const [server, setServer] = useState(initialServer);
  const [login, setLogin] = useState(initialLogin);
  const [password, setPassword] = useState("");
  const [repeat, setRepeat] = useState("");
  const [device, setDevice] = useState(initialDevice);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<LoginProblem | null>(null);
  const signUp = mode === "signUp";

  const submit = async (e?: React.FormEvent) => {
    e?.preventDefault();
    if (busy) return;
    setProblem(null);
    // Писем нет, сбросить пароль можно только на сервере — опечатку ловим здесь.
    if (signUp && password !== repeat) {
      setProblem("passwordMismatch");
      return;
    }
    setBusy(true);
    try {
      await call(signUp ? "sign_up" : "sign_in", { server, login, password, deviceName: device });
      setPassword("");
      setRepeat("");
    } catch (err) {
      const code = errorText(err) as LoginProblem;
      setProblem(code in problemText ? code : "server");
    } finally {
      setBusy(false);
    }
  };

  const problemKey = problem === "tooManyAttempts" && signUp ? "registration_too_many" : problem && problemText[problem];

  return (
    <form onSubmit={submit}>
      <label className="field-label" htmlFor="server">
        {t("account_server")}
      </label>
      <input
        id="server"
        className={problem === "badServer" ? "field error" : "field"}
        value={server}
        disabled={busy}
        spellCheck={false}
        autoComplete="url"
        onChange={(e) => setServer(e.target.value.trim())}
      />
      <label className="field-label" htmlFor="login">
        {t("account_login")}
      </label>
      <input
        id="login"
        className="field"
        value={login}
        disabled={busy}
        spellCheck={false}
        autoComplete="username"
        maxLength={signUp ? 32 : 100}
        onChange={(e) => setLogin(e.target.value)}
        autoFocus={!initialLogin}
      />
      {signUp && <div className="hint">{t("account_login_rules")}</div>}
      <label className="field-label" htmlFor="password">
        {t("account_password")}
      </label>
      <input
        id="password"
        className="field"
        type="password"
        value={password}
        disabled={busy}
        autoComplete={signUp ? "new-password" : "current-password"}
        maxLength={500}
        onChange={(e) => setPassword(e.target.value)}
        autoFocus={Boolean(initialLogin)}
      />
      {signUp && (
        <>
          <label className="field-label" htmlFor="password-repeat">
            {t("account_password_repeat")}
          </label>
          <input
            id="password-repeat"
            className={problem === "passwordMismatch" ? "field error" : "field"}
            type="password"
            value={repeat}
            disabled={busy}
            autoComplete="new-password"
            maxLength={500}
            onChange={(e) => setRepeat(e.target.value)}
          />
          <div className="hint">{t("account_password_rules")}</div>
        </>
      )}
      <label className="field-label" htmlFor="device">
        {t("account_device")}
      </label>
      <input
        id="device"
        className="field"
        value={device}
        disabled={busy}
        maxLength={100}
        onChange={(e) => setDevice(e.target.value)}
      />
      <div className="hint">{t("account_device_hint")}</div>
      {problemKey && <div className="hint error">{t(problemKey)}</div>}
      <div className="spacer" />
      <button className="btn primary wide" type="submit" disabled={busy}>
        {signUp ? t(busy ? "account_signing_up" : "account_sign_up") : t(busy ? "account_signing_in" : "account_sign_in")}
      </button>
      {onMode && (
        <button type="button" className="btn text wide" disabled={busy} onClick={() => onMode(signUp ? "signIn" : "signUp")}>
          {t(signUp ? "account_have_account" : "account_no_account")}
        </button>
      )}
      <div className="hint">{t("account_password_hint")}</div>
    </form>
  );
}

function Devices() {
  const { now, run } = useApp();
  const [devices, setDevices] = useState<RemoteDevice[] | null>(null);
  const [failed, setFailed] = useState(false);
  const [reload, setReload] = useState(0);
  const [revoking, setRevoking] = useState<RemoteDevice | null>(null);
  const [revokeFailed, setRevokeFailed] = useState(false);

  useEffect(() => {
    let alive = true;
    call<RemoteDevice[] | null>("devices").then((list) => {
      if (!alive) return;
      setFailed(list === null);
      setDevices(list ? [...list].sort((a, b) => Number(b.current) - Number(a.current) || (b.lastSeenAt ?? 0) - (a.lastSeenAt ?? 0)) : null);
    });
    return () => {
      alive = false;
    };
  }, [reload]);

  return (
    <>
      <div className="settings-section">{t("account_devices")}</div>
      {failed ? (
        <div className="settings-row">
          <span className="grow muted">{t("account_devices_failed")}</span>
          <button className="btn text" onClick={() => setReload((n) => n + 1)}>
            {t("retry")}
          </button>
        </div>
      ) : devices === null ? (
        <div className="muted">{t("loading")}</div>
      ) : (
        devices.map((d) => (
          <div className="device" key={d.id}>
            <div className="grow">
              <div>{d.name || d.platform}</div>
              <div className="sub">
                {d.current ? t("device_current") : d.lastSeenAt !== null ? t("device_seen", F.deadline(d.lastSeenAt, now)) : ""}
              </div>
            </div>
            {!d.current && (
              <button className="btn text danger" onClick={() => setRevoking(d)}>
                {t("device_revoke")}
              </button>
            )}
          </div>
        ))
      )}
      {revokeFailed && <div className="hint error">{t("device_revoke_failed")}</div>}
      {revoking && (
        <Confirm
          title={t("device_revoke_title", revoking.name || revoking.platform)}
          text={t("device_revoke_text")}
          confirm={t("device_revoke")}
          danger
          onCancel={() => setRevoking(null)}
          onConfirm={async () => {
            const target = revoking;
            setRevoking(null);
            const ok = await run<boolean>("revoke_device", { id: target.id });
            setRevokeFailed(!ok);
            setReload((n) => n + 1);
          }}
        />
      )}
    </>
  );
}

function Connected({ account }: { account: AccountState }) {
  const { snap, now, run } = useApp();
  const [confirmSignOut, setConfirmSignOut] = useState(false);
  const needsLogin = snap.sync.state === "needsLogin";
  return (
    <>
      <div style={{ marginTop: 8, fontSize: 16, fontWeight: 600 }}>{t("account_connected", account.login, serverHost(account.server))}</div>
      {account.deviceName && <div className="muted">{t("account_this_device", account.deviceName)}</div>}
      <div className="spacer" />
      <SyncIndicator status={snap.sync} unsent={snap.unsent} onClick={() => run("sync_now")} />
      <div className="muted">{syncStatusText(snap.sync, now)}</div>
      {snap.unsent > 0 && <div className="muted">{plural("account_unsent", snap.unsent)}</div>}
      <div className="spacer" />
      <button className="btn" disabled={snap.sync.state === "running" || needsLogin} onClick={() => run("sync_now")}>
        {t("account_sync_now")}
      </button>
      {snap.conflicts.length > 0 && (
        <div style={{ margin: "10px -12px 0" }}>
          <ConflictsBanner />
        </div>
      )}
      {!needsLogin && <Devices />}
      <div className="spacer" />
      <div className="spacer" />
      <button className="btn text danger" onClick={() => setConfirmSignOut(true)}>
        {t("account_sign_out")}
      </button>
      {confirmSignOut && (
        <Confirm
          title={t("sign_out_title")}
          confirm={t("sign_out_confirm")}
          danger
          onCancel={() => setConfirmSignOut(false)}
          onConfirm={() => {
            setConfirmSignOut(false);
            run("sign_out");
          }}
        >
          <p>{t("sign_out_text")}</p>
          {snap.unsent > 0 && <p>{t("sign_out_unsent", snap.unsent)}</p>}
        </Confirm>
      )}
    </>
  );
}

export function Account() {
  const { snap } = useApp();
  const account = snap.account;
  const [mode, setMode] = useState<LoginMode>("signIn");
  return (
    <>
      <TopBar title={t("account_title")} />
      <div className="content padded">
        {account === null ? (
          <>
            <div className="muted" style={{ marginTop: 6 }}>
              {t("account_intro")}
            </div>
            <LoginForm
              key={mode}
              mode={mode}
              onMode={setMode}
              server={snap.lastServer}
              login={mode === "signIn" ? snap.lastLogin : ""}
              device={snap.defaultDeviceName}
            />
          </>
        ) : (
          <>
            {snap.sync.state === "needsLogin" && (
              <>
                <div className="notice">{t("account_needs_login")}</div>
                <LoginForm server={account.server} login={account.login} device={account.deviceName || snap.defaultDeviceName} />
                <div className="spacer" />
              </>
            )}
            <Connected account={account} />
          </>
        )}
      </div>
    </>
  );
}
