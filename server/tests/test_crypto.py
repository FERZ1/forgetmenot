"""Проверки шифрования: формат, целостность, привязка к месту, ключи.

Нужна только библиотека cryptography — без базы и без веб-фреймворка.
Запуск из каталога server:  python3 -m pytest tests/test_crypto.py -v
"""

from __future__ import annotations

import os
import tempfile
import unittest
import uuid

from fmn import crypto
from fmn.crypto import DataKey, DecryptionError, MasterKey, MasterKeyError

USER_A = uuid.UUID("11111111-1111-4111-8111-111111111111")
USER_B = uuid.UUID("22222222-2222-4222-8222-222222222222")
ITEM_1 = uuid.UUID("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
ITEM_2 = uuid.UUID("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")


def _dk(user=USER_A) -> DataKey:
    return DataKey(crypto.new_data_key(), user)


class RoundTripTests(unittest.TestCase):
    def test_text_roundtrip(self):
        dk = _dk()
        blob = dk.encrypt_text("Собрать ПК Иванову — проверить БП 🌸", "item", ITEM_1)
        self.assertEqual(dk.decrypt_text(blob, "item", ITEM_1), "Собрать ПК Иванову — проверить БП 🌸")

    def test_json_roundtrip(self):
        dk = _dk()
        content = {"title": "Задача", "body": "**markdown**", "recurrence": None}
        self.assertEqual(dk.decrypt_json(dk.encrypt_json(content, "p", ITEM_1), "p", ITEM_1), content)

    def test_ciphertext_does_not_contain_plaintext(self):
        dk = _dk()
        secret = "секретный_маркер_42".encode()
        self.assertNotIn(secret, dk.encrypt(secret, "item", ITEM_1))

    def test_same_text_encrypts_differently_each_time(self):
        """Случайный nonce: одинаковые заголовки не выдают себя одинаковым шифротекстом."""
        dk = _dk()
        a = dk.encrypt_text("одно и то же", "item", ITEM_1)
        b = dk.encrypt_text("одно и то же", "item", ITEM_1)
        self.assertNotEqual(a, b)

    def test_format_byte_and_length(self):
        dk = _dk()
        blob = dk.encrypt(b"x", "c")
        self.assertEqual(blob[0], crypto.FORMAT)
        self.assertEqual(len(blob), 1 + crypto.NONCE_LEN + 1 + crypto.TAG_LEN)

    def test_accepts_memoryview_from_database(self):
        dk = _dk()
        blob = dk.encrypt_text("из базы", "c")
        self.assertEqual(dk.decrypt_text(memoryview(blob), "c"), "из базы")


class IntegrityTests(unittest.TestCase):
    def test_flipped_bit_is_rejected(self):
        dk = _dk()
        blob = bytearray(dk.encrypt_text("целое", "item", ITEM_1))
        blob[-1] ^= 0x01
        with self.assertRaises(DecryptionError):
            dk.decrypt_text(bytes(blob), "item", ITEM_1)

    def test_payload_moved_to_another_item_is_rejected(self):
        """Тот, кто может писать в базу, не переставит заголовок одной задачи в другую."""
        dk = _dk()
        blob = dk.encrypt_text("задача 1", "item", ITEM_1)
        with self.assertRaises(DecryptionError):
            dk.decrypt_text(blob, "item", ITEM_2)

    def test_payload_moved_to_another_field_is_rejected(self):
        dk = _dk()
        blob = dk.encrypt_text("название", "category-name", ITEM_1)
        with self.assertRaises(DecryptionError):
            dk.decrypt_text(blob, "item-payload", ITEM_1)

    def test_other_users_key_cannot_read(self):
        blob = _dk(USER_A).encrypt_text("моё", "item", ITEM_1)
        with self.assertRaises(DecryptionError):
            _dk(USER_A).decrypt_text(blob, "item", ITEM_1)  # другой случайный ключ

    def test_same_key_bytes_bound_to_other_user_cannot_read(self):
        """Даже если ключи совпали бы, контекст пользователя не даст прочитать."""
        raw = crypto.new_data_key()
        blob = DataKey(raw, USER_A).encrypt_text("моё", "item", ITEM_1)
        with self.assertRaises(DecryptionError):
            DataKey(raw, USER_B).decrypt_text(blob, "item", ITEM_1)

    def test_garbage_and_truncated_input(self):
        dk = _dk()
        for junk in (b"", b"\x01", b"\x02" + os.urandom(40), os.urandom(5)):
            with self.assertRaises(DecryptionError):
                dk.decrypt(junk, "c")


class BlindIndexTests(unittest.TestCase):
    def test_case_and_spaces_do_not_matter(self):
        dk = _dk()
        self.assertEqual(dk.blind_index("tag", "ПК"), dk.blind_index("tag", "  пк "))

    def test_different_values_differ(self):
        dk = _dk()
        self.assertNotEqual(dk.blind_index("tag", "ПК"), dk.blind_index("tag", "сборка"))

    def test_index_is_per_user(self):
        """Один и тот же тег у двух пользователей не даёт совпадающих индексов."""
        self.assertNotEqual(_dk(USER_A).blind_index("tag", "ПК"), _dk(USER_B).blind_index("tag", "ПК"))

    def test_index_is_per_purpose(self):
        dk = _dk()
        self.assertNotEqual(dk.blind_index("tag", "ВПН"), dk.blind_index("category-name", "ВПН"))

    def test_index_does_not_reveal_value(self):
        dk = _dk()
        index = dk.blind_index("tag", "клиент")
        self.assertEqual(len(index), 64)
        self.assertNotIn("клиент", index)


class MasterKeyTests(unittest.TestCase):
    def test_wrap_unwrap(self):
        master = MasterKey.generate()
        dek = crypto.new_data_key()
        self.assertEqual(master.unwrap(master.wrap(dek, USER_A), USER_A), dek)

    def test_wrapped_key_is_bound_to_user(self):
        master = MasterKey.generate()
        wrapped = master.wrap(crypto.new_data_key(), USER_A)
        with self.assertRaises(DecryptionError):
            master.unwrap(wrapped, USER_B)

    def test_wrong_master_key_is_named_by_fingerprint(self):
        """Чужой ключ узнаётся сразу и с понятным сообщением, а не ошибкой расшифровки."""
        right, wrong = MasterKey.generate(), MasterKey.generate()
        wrapped = right.wrap(crypto.new_data_key(), USER_A)
        with self.assertRaises(MasterKeyError) as caught:
            wrong.unwrap(wrapped, USER_A)
        self.assertIn(right.fingerprint_hex, str(caught.exception))
        self.assertIn(wrong.fingerprint_hex, str(caught.exception))
        self.assertEqual(crypto.fingerprint_of(wrapped), right.fingerprint_hex)

    def test_repr_never_shows_the_key(self):
        master = MasterKey.generate()
        self.assertNotIn(master.encoded(), repr(master))
        dk = _dk()
        self.assertNotIn(dk.raw.hex(), repr(dk))

    def test_file_roundtrip_in_openssl_format(self):
        master = MasterKey.generate()
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "master.key")
            with open(path, "w") as fh:
                fh.write(master.encoded() + "\n")  # как пишет openssl rand -base64 32
            os.chmod(path, 0o400)
            self.assertEqual(MasterKey.from_file(path).raw, master.raw)
            self.assertEqual(crypto.key_file_warnings(path), [])

    def test_loose_permissions_are_reported(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "master.key")
            with open(path, "w") as fh:
                fh.write(MasterKey.generate().encoded())
            os.chmod(path, 0o644)
            self.assertTrue(crypto.key_file_warnings(path))

    def test_missing_or_malformed_key_file_fails_loudly(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(MasterKeyError):
                MasterKey.from_file(os.path.join(tmp, "нет-такого"))
            for bad in ("не base64 !!!", "c2hvcnQ=", ""):
                path = os.path.join(tmp, "bad.key")
                with open(path, "w") as fh:
                    fh.write(bad)
                with self.assertRaises(MasterKeyError):
                    MasterKey.from_file(path)

    def test_login_fingerprint_hides_login_and_ignores_case(self):
        master = MasterKey.generate()
        a = crypto.login_fingerprint(master, "ColdPipa")
        self.assertEqual(a, crypto.login_fingerprint(master, "coldpipa"))
        self.assertNotIn("coldpipa", a.lower())
        self.assertNotEqual(a, crypto.login_fingerprint(MasterKey.generate(), "ColdPipa"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
