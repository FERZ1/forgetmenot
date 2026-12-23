// Проверка перед выкладкой: подпись обновления (.sig от tauri build) сходится с
// открытым ключом, который зашивается в программу (переменная TAURI_UPDATER_PUBKEY),
// и в подписи записана версия выпуска. Иначе программа на компьютерах отвергла бы
// обновление, а узнали бы мы об этом только при следующем выпуске — когда помочь
// может лишь ручная установка.
//
// Запуск: node scripts/check-update-signature.mjs <установщик> <версия>
// Подпись — рядом, «<установщик>.sig»; открытый ключ — в TAURI_UPDATER_PUBKEY.

import { createHash, createPublicKey, verify } from "node:crypto";
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";

// Начало записи открытого ключа Ed25519 в формате SPKI: дальше 32 байта ключа.
const ED25519_SPKI = Buffer.from("302a300506032b6570032100", "hex");
const BASE64 = /^[A-Za-z0-9+/]+={0,2}$/;

// keys — дело в ключах (секрет или переменная в GitHub), иначе — в самой сборке.
export class SignatureProblem extends Error {
  constructor(message, keys = true) {
    super(message);
    this.keys = keys;
  }
}

// Строгий base64: программа обновлений читает ключ так же строго, и лишний
// символ (скажем, «= » в начале) сломал бы ей проверку.
function decode(value, what) {
  const text = (value ?? "").trim();
  if (!text || text.length % 4 !== 0 || !BASE64.test(text)) {
    throw new SignatureProblem(`${what}: это не base64 — лишние символы или пусто`);
  }
  return Buffer.from(text, "base64");
}

// Ключ и подпись Tauri — текст minisign, ещё раз закодированный в base64.
function minisign(value, what) {
  const lines = decode(value, what).toString("utf8").split(/\r?\n/);
  if (!lines[0]?.startsWith("untrusted comment:")) {
    throw new SignatureProblem(`${what}: внутри не ключ и не подпись Tauri`);
  }
  return lines;
}

function exactly(line, length, what) {
  const raw = decode(line, what);
  if (raw.length !== length) throw new SignatureProblem(`${what}: неверная длина`);
  return raw;
}

export function checkSignature({ pubkey, signature, data, version }) {
  const keyLines = minisign(pubkey, "TAURI_UPDATER_PUBKEY");
  const key = exactly(keyLines[1], 42, "TAURI_UPDATER_PUBKEY");
  if (key.subarray(0, 2).toString("latin1") !== "Ed") {
    throw new SignatureProblem("TAURI_UPDATER_PUBKEY: это не открытый ключ подписи");
  }
  const keyId = key.subarray(2, 10);

  const sigLines = minisign(signature, "подпись .sig");
  const sig = exactly(sigLines[1], 74, "подпись .sig");
  const algorithm = sig.subarray(0, 2).toString("latin1");
  if (algorithm !== "ED" && algorithm !== "Ed") {
    throw new SignatureProblem("подпись .sig: незнакомый вид подписи", false);
  }
  if (!sig.subarray(2, 10).equals(keyId)) {
    throw new SignatureProblem(
      "ключи от разных пар — TAURI_UPDATER_PUBKEY не подходит к TAURI_SIGNING_PRIVATE_KEY",
    );
  }
  const prefix = "trusted comment: ";
  if (!sigLines[2]?.startsWith(prefix)) {
    throw new SignatureProblem("подпись .sig: нет заверенного комментария", false);
  }
  const trusted = sigLines[2].slice(prefix.length);
  const globalSig = exactly(sigLines[3], 64, "подпись .sig");

  const publicKey = createPublicKey({
    key: Buffer.concat([ED25519_SPKI, key.subarray(10)]),
    format: "der",
    type: "spki",
  });
  // «ED» — подписан отпечаток BLAKE2b-512 файла, «Ed» (старый вид) — сам файл.
  const message = algorithm === "ED" ? createHash("blake2b512").update(data).digest() : data;
  if (!verify(null, message, publicKey, sig.subarray(10))) {
    throw new SignatureProblem("подпись не сходится с файлом установщика", false);
  }
  const commented = Buffer.concat([sig.subarray(10), Buffer.from(trusted, "utf8")]);
  if (!verify(null, commented, publicKey, globalSig)) {
    throw new SignatureProblem("заверенный комментарий подписи повреждён", false);
  }

  const signed = trusted
    .split("\t")
    .find((field) => field.startsWith("version:"))
    ?.slice("version:".length);
  if (!signed) {
    throw new SignatureProblem("в подписи нет версии — программа такое обновление не примет", false);
  }
  if (signed.replace(/^v/, "") !== String(version).replace(/^v/, "")) {
    throw new SignatureProblem(`в подписи версия ${signed}, а выпуск — ${version}`, false);
  }
  // Номер ключа — как его пишет minisign в первой строке .pub: байты в обратном порядке.
  return { keyId: Buffer.from(keyId).reverse().toString("hex").toUpperCase(), version: signed };
}

function main([setup, version]) {
  if (!setup || !version) {
    console.log("Запуск: node scripts/check-update-signature.mjs <установщик> <версия>");
    process.exit(2);
  }
  try {
    const result = checkSignature({
      pubkey: process.env.TAURI_UPDATER_PUBKEY,
      signature: readFileSync(`${setup}.sig`, "utf8"),
      data: readFileSync(setup),
      version,
    });
    console.log(
      `Подпись обновления сходится с открытым ключом ${result.keyId}, версия ${result.version}.`,
    );
  } catch (error) {
    if (!(error instanceof SignatureProblem)) throw error;
    const hint = error.keys
      ? "Заведите ключ заново: docs/deploy.md, «Обновление приложений по кнопке»."
      : "Это ошибка сборки, а не ключей: выкладка остановлена, установленные программы не затронуты.";
    console.log(`::error::Подпись обновления не годится: ${error.message}. ${hint}`);
    process.exit(1);
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main(process.argv.slice(2));
}
