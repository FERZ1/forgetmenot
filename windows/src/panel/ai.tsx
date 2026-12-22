// ИИ (этап 7): поле запроса в редакторе, ответ в карточке и настройки моделей.
// Запрос уходит на сервер вместе с задачей, отвечает сервер — устройство только
// показывает. Без сервера и без включённого ИИ всё остальное работает как раньше.

import { useEffect, useState } from "react";
import * as A from "../lib/ai";
import { call, errorText } from "../lib/backend";
import * as F from "../lib/format";
import { currentLang, t } from "../lib/i18n";
import { dayOf } from "../lib/time";
import type { AiProvider, AiProviderChange, AiProviderId, AiState, AiTestResult, Item, Snapshot } from "../lib/types";
import { inTrash, MAX_AI_PROMPT, MAX_BODY } from "../lib/types";
import { useApp } from "./App";
import { Chip } from "./components";
import { MarkdownView } from "./content";

// ——— Состояние ИИ с сервера: одно на окно, чтобы редактор не спрашивал сервер каждый раз.

const FRESH_MS = 5 * 60_000;
let cached: { account: string; state: AiState; at: number } | null = null;
let inflight: Promise<void> | null = null;
const listeners = new Set<() => void>();

const accountKey = (snap: Snapshot) => (snap.account ? `${snap.account.server}|${snap.account.login}` : null);

function publish(account: string, state: AiState) {
  cached = { account, state, at: Date.now() };
  listeners.forEach((l) => l());
}

function refresh(account: string) {
  inflight ??= call<AiState>("ai_state")
    .then((state) => publish(account, state))
    .catch((e) => {
      // Нет связи — оставляем, что знали; сервер нас больше не знает — ИИ не показываем.
      const text = errorText(e);
      if ((text === "notSignedIn" || text === "needsLogin") && cached?.account === account) cached = null;
    })
    .finally(() => {
      inflight = null;
      listeners.forEach((l) => l());
    });
}

/** Настройки ИИ этой учётной записи; null — нет сервера или ещё не знаем. */
export function useAiState(): AiState | null {
  const { snap } = useApp();
  const account = accountKey(snap);
  const [, rerender] = useState(0);
  useEffect(() => {
    const listener = () => rerender((n) => n + 1);
    listeners.add(listener);
    return () => void listeners.delete(listener);
  }, []);
  useEffect(() => {
    if (account && (cached?.account !== account || Date.now() - cached.at > FRESH_MS)) refresh(account);
  }, [account]);
  return account && cached?.account === account ? cached.state : null;
}

function aiError(e: unknown): string {
  const text = errorText(e);
  switch (text) {
    case "notSignedIn":
    case "needsLogin":
      return t("ai_needs_server");
    case "offline":
      return t("feed_offline");
    default:
      if (text.startsWith("rejected:")) {
        // Объяснение сервера — по-русски; разбор полей от FastAPI (JSON) людям не показываем.
        const detail = text.slice("rejected:".length).trim();
        return detail && !/^[[{]/.test(detail) ? detail : t("ai_save_bad");
      }
      return t("feed_failed");
  }
}

const moment = (ms: number) => `${F.shortDate(dayOf(ms))}, ${F.time(ms)}`;

// ——— Редактор: текст запроса и модель.

export function AiFields({
  prompt,
  provider,
  deep,
  had,
  onPrompt,
  onProvider,
  onDeep,
}: {
  prompt: string;
  provider: AiProviderId | null;
  /** Глубокий анализ (0.8.1): своя нейросеть рассуждает перед ответом. */
  deep: boolean;
  /** У записи уже был запрос: поле показываем, даже если ИИ сейчас выключен. */
  had: boolean;
  onPrompt: (text: string) => void;
  onProvider: (id: AiProviderId | null) => void;
  onDeep: (deep: boolean) => void;
}) {
  const state = useAiState();
  if (!state?.enabled && !had && !prompt) return null;
  const options = A.choosableProviders(state, provider);
  const target = A.targetProvider(provider, state);
  const asking = prompt.trim() !== "";
  return (
    <>
      <label className="label" htmlFor="ai-prompt" style={{ display: "block" }}>
        {t("field_ai")}
      </label>
      <textarea
        id="ai-prompt"
        className="field"
        rows={3}
        style={{ minHeight: 72 }}
        value={prompt}
        maxLength={MAX_AI_PROMPT}
        placeholder={t("ai_prompt_placeholder")}
        onChange={(e) => onPrompt(e.target.value)}
      />
      {asking && (
        <div className="chips ai-models" role="group" aria-label={t("ai_model")}>
          <Chip label={t("ai_model_default", A.providerTitle(state, state?.defaultProvider ?? "home"))} on={provider === null} onClick={() => onProvider(null)} />
          {options.map((id) => (
            <Chip key={id} label={A.providerTitle(state, id)} on={provider === id} onClick={() => onProvider(id)} />
          ))}
        </div>
      )}
      {asking && state?.enabled && options.length === 0 && <div className="hint">{t("ai_none_ready")}</div>}
      {asking && A.deepAvailable(provider, state) && (
        <>
          <label className="radio ai-deep">
            <input type="checkbox" checked={deep} onChange={(e) => onDeep(e.target.checked)} />
            <span>{t("ai_deep")}</span>
          </label>
          <div className="hint">{t("ai_deep_hint")}</div>
        </>
      )}
      {asking && A.isCloud(target) && <div className="hint">{t("ai_cloud_note", A.providerTitle(state, target))}</div>}
      <div className="hint">{!asking && had ? t("ai_cleared") : t("ai_prompt_hint")}</div>
    </>
  );
}

// ——— Карточка: что с запросом и ответ.

export function AiBlock({ item }: { item: Item }) {
  const { snap, now, run, snack } = useApp();
  const state = useAiState();
  const view = A.aiView(item);
  if (!view || !item.ai) return null;
  const answer = view.answer;
  const target = A.providerTitle(state, view.provider ?? state?.defaultProvider ?? null) || t("ai_settings");

  const status = ((): string | null => {
    switch (view.stage) {
      case "unsent":
        return snap.account ? t("ai_status_unsent") : t("ai_status_no_server");
      case "queued":
        return t("ai_status_queued");
      case "running":
        return t("ai_status_running", target);
      case "waiting":
        return view.error ?? t("ai_status_waiting", target);
      case "failed":
        return view.error ?? t("ai_status_failed");
      default:
        return null;
    }
  })();

  const askAgain = async () => {
    if (await run<boolean>("ai_ask_again", { id: item.id })) snack(t("ai_asked_again"));
  };
  const copy = async () => {
    if (!answer) return;
    try {
      await navigator.clipboard.writeText(answer.text);
      snack(t("ai_copied"));
    } catch {
      snack(t("copy_failed"));
    }
  };
  const insert = async () => {
    if (!answer) return;
    const heading = t("ai_insert_heading", answer.model || A.providerTitle(state, answer.provider), moment(answer.at));
    const next: Item = { ...item, body: A.appendAnswer(item.body, heading, answer.text, MAX_BODY), updatedAt: Date.now() };
    if ((await run<null>("put_item", { item: next })) !== undefined) snack(t("ai_inserted"), () => run("put_item", { item }));
  };

  return (
    <div className="block ai-block">
      <div className="ai-head">
        <span className="ai-name">{t("ai_answer_title")}</span>
        {answer && <span className="ai-meta">{F.deadline(answer.at, now)}</span>}
      </div>
      {item.ai.mode === "deep" && <div className="ai-mode">{t("ai_deep_label")}</div>}
      <div className="ai-prompt" title={item.ai.prompt}>
        {t("ai_your_request", item.ai.prompt)}
      </div>
      {status && <div className={`ai-status ${view.stage}`}>{status}</div>}
      {answer && (
        <>
          {view.old && <div className="hint">{t("ai_answer_old")}</div>}
          <MarkdownView text={answer.text} />
          {answer.finish === "length" && <div className="hint">{t("ai_answer_cut")}</div>}
          <div className="ai-meta">
            {A.providerTitle(state, answer.provider)}
            {answer.model && ` · ${answer.model}`}
          </div>
        </>
      )}
      {(answer || A.canAskAgain(view)) && (
        <div className="buttons ai-buttons">
          {A.canAskAgain(view) && !inTrash(item) && (
            <button className="btn" onClick={askAgain}>
              {t("ai_ask_again")}
            </button>
          )}
          {answer && (
            <button className="btn text" onClick={copy}>
              {t("ai_copy")}
            </button>
          )}
          {answer && !inTrash(item) && (
            <button className="btn text" onClick={insert}>
              {t("ai_insert")}
            </button>
          )}
        </div>
      )}
    </div>
  );
}

// ——— Настройки: модель по умолчанию и провайдеры.

function ProviderRow({ provider, open, onToggle, onState }: { provider: AiProvider; open: boolean; onToggle: () => void; onState: (s: AiState) => void }) {
  const [title, setTitle] = useState(provider.title);
  const [baseUrl, setBaseUrl] = useState(provider.baseUrl);
  const [model, setModel] = useState(provider.model);
  const [key, setKey] = useState("");
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState<{ ok: boolean; text: string } | null>(null);

  // Сохранили — поля берут то, что принял сервер.
  useEffect(() => {
    setTitle(provider.title);
    setBaseUrl(provider.baseUrl);
    setModel(provider.model);
  }, [provider.title, provider.baseUrl, provider.model]);
  // Ключ не держим, когда строку свернули.
  useEffect(() => {
    if (!open) setKey("");
  }, [open]);

  const change: AiProviderChange = {};
  if (provider.custom && title.trim() !== provider.title) change.title = title.trim();
  if (provider.custom && baseUrl.trim() !== provider.baseUrl) change.baseUrl = baseUrl.trim();
  if (model.trim() !== provider.model) change.model = model.trim();
  if (key.trim()) change.key = key.trim();
  const changed = Object.keys(change).length > 0;

  const save = async (what: AiProviderChange): Promise<boolean> => {
    setBusy(true);
    setNote(null);
    try {
      onState(await call<AiState>("ai_provider", { provider: provider.id, change: what }));
      setKey("");
      setNote({ ok: true, text: t("ai_saved") });
      return true;
    } catch (e) {
      setNote({ ok: false, text: aiError(e) });
      return false;
    } finally {
      setBusy(false);
    }
  };
  const check = async () => {
    if (changed && !(await save(change))) return;
    setBusy(true);
    setNote({ ok: true, text: t("ai_checking") });
    try {
      const r = await call<AiTestResult>("ai_test", { provider: provider.id });
      setNote(
        r.ok
          ? { ok: true, text: t("ai_check_ok", r.model ?? provider.model, A.seconds(r.ms ?? 0, currentLang())) }
          : { ok: false, text: t("ai_check_fail", r.error ?? t("ai_status_failed")) },
      );
    } catch (e) {
      setNote({ ok: false, text: aiError(e) });
    } finally {
      setBusy(false);
    }
  };

  const badge = provider.ready ? t("ai_ready") : provider.custom ? t("ai_not_set") : t("ai_no_key");
  const id = `ai-${provider.id}`;
  return (
    <div className={open ? "ai-provider open" : "ai-provider"}>
      <button className="ai-provider-head" onClick={onToggle} aria-expanded={open}>
        <span className="grow">{provider.title}</span>
        <span className={provider.ready ? "ai-badge ready" : "ai-badge"}>{badge}</span>
        <span className="ai-chevron" aria-hidden>
          {open ? "▴" : "▾"}
        </span>
      </button>
      {open && (
        <div className="ai-provider-body">
          {provider.custom && (
            <>
              <label className="field-label" htmlFor={`${id}-title`}>
                {t("ai_name")}
              </label>
              <input id={`${id}-title`} className="field" value={title} maxLength={40} onChange={(e) => setTitle(e.target.value)} />
              <label className="field-label" htmlFor={`${id}-url`}>
                {t("ai_address")}
              </label>
              <input
                id={`${id}-url`}
                className="field mono"
                value={baseUrl}
                maxLength={300}
                spellCheck={false}
                placeholder="https://ai.example.com/v1"
                onChange={(e) => setBaseUrl(e.target.value)}
              />
              <div className="hint">{t("ai_address_hint")}</div>
            </>
          )}
          <label className="field-label" htmlFor={`${id}-model`}>
            {t("ai_model")}
          </label>
          <input id={`${id}-model`} className="field mono" value={model} maxLength={100} spellCheck={false} onChange={(e) => setModel(e.target.value)} />
          <div className="hint">{provider.custom ? t("ai_model_hint") : t("ai_model_cloud_hint")}</div>
          <label className="field-label" htmlFor={`${id}-key`}>
            {t("ai_key")}
          </label>
          <input
            id={`${id}-key`}
            className="field mono"
            type="password"
            autoComplete="off"
            spellCheck={false}
            value={key}
            maxLength={500}
            placeholder={provider.keySet ? "••••••••••••" : t("ai_key_placeholder")}
            onChange={(e) => setKey(e.target.value)}
          />
          {provider.keySet ? (
            <div className="hint">{t("ai_key_set")}</div>
          ) : (
            provider.custom && <div className="hint">{t("ai_key_optional")}</div>
          )}
          {provider.id === "glm" && <div className="hint">{t("ai_glm_note")}</div>}
          <div className="buttons" style={{ marginTop: 12 }}>
            <button className="btn primary" disabled={busy || !changed} onClick={() => save(change)}>
              {t("action_save")}
            </button>
            <button className="btn" disabled={busy} onClick={check}>
              {t("ai_check")}
            </button>
            {provider.keySet && (
              <button className="btn text danger" disabled={busy} onClick={() => save({ key: "" })}>
                {t("ai_remove_key")}
              </button>
            )}
          </div>
          {note && <div className={note.ok ? "hint ok" : "hint error"}>{note.text}</div>}
        </div>
      )}
    </div>
  );
}

export function AiSettingsSection() {
  const { snap } = useApp();
  const account = accountKey(snap);
  const [state, setState] = useState<AiState | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [open, setOpen] = useState<AiProviderId | null>(null);

  const apply = (s: AiState) => {
    setState(s);
    setProblem(null);
    if (account) publish(account, s);
  };
  useEffect(() => {
    call<AiState>("ai_state")
      .then(apply)
      .catch((e) => setProblem(aiError(e)));
  }, [account]);

  const setDefault = async (id: AiProviderId) => {
    if (!state || state.defaultProvider === id) return;
    try {
      apply(await call<AiState>("ai_default", { provider: id }));
    } catch (e) {
      setProblem(aiError(e));
    }
  };

  if (problem && !state) return <div className="hint first">{problem}</div>;
  if (!state) return null;
  if (!state.enabled) return <div className="hint first">{t("ai_disabled")}</div>;
  const choices = A.choosableProviders(state, state.defaultProvider);
  return (
    <>
      <div className="hint first">{t("ai_intro")}</div>
      <div className="label">{t("ai_default_model")}</div>
      <div className="chips">
        {choices.map((id) => (
          <Chip key={id} label={A.providerTitle(state, id)} on={state.defaultProvider === id} onClick={() => setDefault(id)} />
        ))}
      </div>
      <div className="hint">{t("ai_per_hour", state.perHour)}</div>
      <div className="ai-providers">
        {state.providers.map((p) => (
          <ProviderRow key={p.id} provider={p} open={open === p.id} onToggle={() => setOpen(open === p.id ? null : p.id)} onState={apply} />
        ))}
      </div>
      <div className="hint">{t("ai_cloud_privacy")}</div>
      {problem && <div className="hint error">{problem}</div>}
    </>
  );
}
