// Серверы (этап 8) в карточке записи: назначение, хостинг, страна, адрес и
// характеристики, «Скопировать IP» и «Открыть панель». Цена с периодом — здесь
// же: её показывают и строка раздела, и карточка.

import { call } from "../lib/backend";
import * as F from "../lib/format";
import { t } from "../lib/i18n";
import * as M from "../lib/money";
import * as S from "../lib/servers";
import type { Item, Money, Repeat, ServerInfo } from "../lib/types";
import type { Ctx } from "./App";
import { useApp } from "./App";

/** «900 ₽ в месяц», «2 700 ₽ в квартал»; другой повтор — словами, без повтора — просто сумма. */
export function priceText(item: Item): string {
  if (!item.money) return t("servers_no_payment");
  const price = M.formatMoney(item.money.amount, item.money.currency);
  switch (S.periodOf(item.repeat)) {
    case "month":
      return t("price_month", price);
    case "quarter":
      return t("price_quarter", price);
    case "half":
      return t("price_half", price);
    case "year":
      return t("price_year", price);
    case "custom":
      return `${price} · ${F.repeatText(item.repeat!)}`;
    case null:
      return price;
  }
}

/** «≈ 900 ₽ в месяц» — для оплаты не помесячно; помесячно или без повтора — ничего. */
export function approxMonthly(money: Money | null, repeat: Repeat | null): string | null {
  const period = S.periodOf(repeat);
  if (!money || period === null || period === "month") return null;
  const amount = M.monthlyEquivalent(money.amount, repeat);
  return amount ? t("servers_month_total", M.formatMoney(amount, money.currency)) : null;
}

/** Подпись пустой группы: «Без назначения», «Хостинг не указан», «Страна не указана». */
export function emptyTitle(field: keyof ServerInfo): string {
  switch (field) {
    case "group":
      return t("servers_no_group");
    case "hosting":
      return t("servers_no_hosting");
    default:
      return t("servers_no_location");
  }
}

export async function copyIp(ip: string, snack: Ctx["snack"]): Promise<void> {
  try {
    await navigator.clipboard.writeText(S.firstIp(ip));
    snack(t("server_ip_copied"));
  } catch {
    snack(t("copy_failed"));
  }
}

/** Панель хостинга — в браузере. Ядро тоже пропускает только http и https. */
export function openPanel(link: string, snack: Ctx["snack"]) {
  if (!S.validLink(link)) return;
  call("open_url", { url: link.trim() }).catch(() => snack(t("link_open_failed")));
}

/** Сведения о сервере в карточке. Пустые поля не показываются. */
export function ServerBlock({ item }: { item: Item }) {
  const { snack } = useApp();
  const s = item.server;
  if (!s) return null;
  const lines = (
    [
      ["server_group", s.group],
      ["server_hosting", s.hosting],
      ["server_location", s.location],
      ["server_specs", s.specs],
    ] as const
  ).filter(([, value]) => value.trim() !== "");
  const ip = s.ip.trim();
  const panel = S.validLink(s.panel);
  if (lines.length === 0 && !ip && !panel) return null;
  return (
    <div className="block server-block">
      {lines.map(([key, value]) => (
        <div key={key} className="server-line">
          <span className="k">{t(key)}</span>
          <span className="v">{value}</span>
        </div>
      ))}
      {ip && (
        <div className="server-line">
          <span className="k">{t("server_ip")}</span>
          <span className="v ip">{ip}</span>
          <button className="btn small" onClick={() => copyIp(ip, snack)}>
            {t("server_copy_ip")}
          </button>
        </div>
      )}
      {panel && (
        <div className="buttons server-panel">
          <button className="btn" onClick={() => openPanel(s.panel, snack)}>
            {t("server_open_panel")}
          </button>
        </div>
      )}
    </div>
  );
}
