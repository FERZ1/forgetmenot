import { describe, expect, it } from "vitest";
import { checkSignature, SignatureProblem } from "./check-update-signature.mjs";

// Образцы из тестов tauri-plugin-updater 2.14.1: одноразовая пара ключей и подпись
// строки «test», сделанная `tauri signer sign --app-version 2.0.0`; второй ключ и
// подпись без версии — образец из minisign-verify.
const PUBLIC_KEY =
  "untrusted comment: minisign public key: A49EF4746FA6E6D7\nRWTX5qZvdPSepDGWg2bz8n6ArQnBMwgQK1geVosorcbLzcunD+KJ+cYe";
const SIGNATURE =
  "untrusted comment: signature from tauri secret key\nRUTX5qZvdPSepPF2zsjvP/L/TQtBLRnWRvaq+4omK1UEugtQp/USrGiI1v762sDy3id3aor7bRC9ETyeot6lMHHrWoZ5hjUM1Qc=\ntrusted comment: timestamp:1791649051\tfile:payload\tversion:2.0.0\nDDq2CLOEl5cQmC2eJRHlnZPVViOZsu1CjpPKQoei4A/XBfkDqGO0B+QMrcrHgEQ5qV3mne75tdFWhJpqUXh9AA==";
const OTHER_PUBLIC_KEY =
  "untrusted comment: minisign public key E7620F1842B4E81F\nRWQf6LRCGA9i53mlYecO4IzT51TGPpvWucNSCh1CBM0QTaLn73Y7GFO3";
const UNVERSIONED_SIGNATURE =
  "untrusted comment: signature from minisign secret key\nRUQf6LRCGA9i559r3g7V1qNyJDApGip8MfqcadIgT9CuhV3EMhHoN1mGTkUidF/z7SrlQgXdy8ofjb7bNJJylDOocrCo8KLzZwo=\ntrusted comment: timestamp:1633700835\tfile:test\tprehashed\nwLMDjy9FLAuxZ3q4NlEvkgtyhrr0gtTu6KC4KBJdITbbOeAi1zBIYo0v4iTgt8jJpIidRJnp94ABQkJAgAooBQ==";

const b64 = (text) => Buffer.from(text).toString("base64");
const good = {
  pubkey: b64(PUBLIC_KEY),
  signature: b64(SIGNATURE),
  data: Buffer.from("test"),
  version: "2.0.0",
};

function problem(changes) {
  try {
    checkSignature({ ...good, ...changes });
  } catch (error) {
    expect(error).toBeInstanceOf(SignatureProblem);
    return error.message;
  }
  throw new Error("проверка должна была отказать");
}

describe("подпись обновления перед выкладкой", () => {
  it("сходится с ключом и версией", () => {
    expect(checkSignature(good)).toEqual({ keyId: "A49EF4746FA6E6D7", version: "2.0.0" });
    // Перевод строки в конце значения переменной не мешает: в программу ключ идёт обрезанным.
    expect(checkSignature({ ...good, pubkey: `${good.pubkey}\n` }).version).toBe("2.0.0");
  });

  it("открытый ключ от другой пары", () => {
    expect(problem({ pubkey: b64(OTHER_PUBLIC_KEY) })).toMatch(/разных пар/);
  });

  it("отличает ошибку ключей от ошибки сборки", () => {
    const kind = (changes) => {
      try {
        checkSignature({ ...good, ...changes });
      } catch (error) {
        return error.keys;
      }
    };
    expect(kind({ pubkey: b64(OTHER_PUBLIC_KEY) })).toBe(true);
    expect(kind({ pubkey: "" })).toBe(true);
    expect(kind({ version: "2.0.1" })).toBe(false);
    expect(kind({ data: Buffer.from("tesT") })).toBe(false);
  });

  it("лишние символы, пусто, не ключ", () => {
    expect(problem({ pubkey: `= ${good.pubkey}` })).toMatch(/не base64/);
    expect(problem({ pubkey: "" })).toMatch(/не base64/);
    expect(problem({ pubkey: undefined })).toMatch(/не base64/);
    expect(problem({ pubkey: b64("просто текст") })).toMatch(/не ключ/);
  });

  it("другой файл, чужая версия, подделанный комментарий", () => {
    expect(problem({ data: Buffer.from("tesT") })).toMatch(/не сходится с файлом/);
    expect(problem({ version: "2.0.1" })).toMatch(/версия 2\.0\.0, а выпуск — 2\.0\.1/);
    const forged = SIGNATURE.replace("version:2.0.0", "version:2.0.1");
    expect(problem({ signature: b64(forged), version: "2.0.1" })).toMatch(/повреждён/);
  });

  it("подпись без версии", () => {
    const unversioned = { pubkey: b64(OTHER_PUBLIC_KEY), signature: b64(UNVERSIONED_SIGNATURE) };
    expect(problem(unversioned)).toMatch(/нет версии/);
  });
});
