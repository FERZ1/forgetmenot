// Поиск по всем записям — на компьютере: сервер видит только шифротекст.

import { useMemo, useState } from "react";
import { t } from "../../lib/i18n";
import { search } from "../../lib/search";
import { useApp } from "../App";
import { ItemRow } from "../components";
import { IconBack } from "../icons";

// Запрос переживает переход в карточку и обратно.
let remembered = "";

/** Найденное: открытые, потом закрытые, корзина в конце. */
export function SearchResults({ query }: { query: string }) {
  const { snap } = useApp();
  const found = useMemo(() => search(snap.items, snap.categories, query), [snap.items, snap.categories, query]);
  if (query.trim() === "") return <div className="empty">{t("search_hint")}</div>;
  if (found.length === 0) return <div className="empty">{t("search_empty")}</div>;
  return (
    <>
      {found.map((i) => (
        <ItemRow key={i.id} item={i} />
      ))}
    </>
  );
}

export function SearchScreen() {
  const { back } = useApp();
  const [query, setQuery] = useState(remembered);
  const change = (value: string) => {
    remembered = value;
    setQuery(value);
  };
  return (
    <>
      <div className="topbar">
        <button className="icon-btn" onClick={back} title={t("back")} aria-label={t("back")}>
          <IconBack />
        </button>
        <input
          className="search-input grow"
          type="search"
          autoFocus
          value={query}
          maxLength={200}
          placeholder={t("search_placeholder")}
          aria-label={t("search")}
          onFocus={(e) => e.target.select()}
          onChange={(e) => change(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Escape" && query) {
              e.preventDefault();
              change("");
            }
          }}
        />
      </div>
      <div className="content">
        <SearchResults query={query} />
      </div>
    </>
  );
}
