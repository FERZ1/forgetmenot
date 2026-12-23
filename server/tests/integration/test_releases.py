"""Обновления по кнопке (0.9.0): выкладка сборок и выдача устройствам."""

from __future__ import annotations

import base64
import hashlib
import os
import re
import uuid

import pytest

from .test_sync import device

APK = b"PK\x03\x04" + b"apk-body-" * 50
EXE = b"MZ" + b"\x90\x00" + b"exe-body-" * 50
# Подпись в том виде, в каком её кладёт рядом с установщиком tauri build (.sig):
# base64 от четырёх строк minisign.
SIGNATURE = base64.b64encode(
    b"untrusted comment: signature from tauri secret key\n"
    b"RUTX5qZvdPSepPF2zsjvP/L/TQtBLRnWRvaq+4omK1UEugtQp/USrGiI1v762sDy3id3aor7bRC9ETyeot6lMHHrWoZ5hjUM1Qc=\n"
    b"trusted comment: timestamp:1791649051\tfile:forgetmenot_0.9.0_x64-setup.exe\tversion:0.9.0\n"
    b"DDq2CLOEl5cQmC2eJRHlnZPVViOZsu1CjpPKQoei4A/XBfkDqGO0B+QMrcrHgEQ5qV3mne75tdFWhJpqUXh9AA==\n"
).decode()


@pytest.fixture(autouse=True)
def empty_channel(sql, releases_dir):
    sql.execute("delete from releases")
    sql.execute("delete from release_upload")
    for path in releases_dir.rglob("*"):
        if path.is_file():
            path.unlink()
    yield


@pytest.fixture
def token(capsys):
    from fmn import cli

    cli.main(["release-token"])
    printed = capsys.readouterr().out
    found = re.search(r"^\s{4}(\S{40,})$", printed, re.M)
    assert found, printed
    return found.group(1)


@pytest.fixture
def phone(client, make_user):
    return device(client, make_user(f"upd_{uuid.uuid4().hex[:8]}"), "Samsung S23+")


def put(client, token, platform="android", body=APK, version="0.9.0", build=412, notes="0.9.0: обновление по кнопке",
        signature=None):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    if signature is not None:
        headers["X-Fmn-Signature"] = signature
    return client.put(f"/api/v1/releases/{platform}", params={"version": version, "build": build, "notes": notes},
                      headers=headers, content=body)


def test_upload_needs_the_release_token(client, phone, token, sql):
    assert put(client, None).status_code == 401
    assert put(client, "someone-elses-token").status_code == 401
    # Токен устройства — не токен выкладки.
    device_token = phone["Authorization"].split()[1]
    assert put(client, device_token).status_code == 401
    # В базе — только хеш.
    stored = sql.execute("select token_hash from release_upload").fetchone()["token_hash"]
    assert stored == hashlib.sha256(token.encode()).hexdigest() and token not in stored
    assert put(client, token).status_code == 201


def test_new_token_cancels_the_old_one(client, token, capsys):
    from fmn import cli

    cli.main(["release-token"])
    assert put(client, token).status_code == 401
    cli.main(["release-token", "--revoke"])
    assert "отозван" in capsys.readouterr().out


def test_no_release_yet(client, phone):
    assert client.get("/api/v1/updates/android", headers=phone).status_code == 204
    assert client.get("/api/v1/updates/windows", headers=phone).status_code == 204


def test_android_release_reaches_devices(client, phone, token, releases_dir):
    created = put(client, token, notes="0.9.0: обновление по кнопке\x07")
    assert created.status_code == 201, created.text
    body = client.get("/api/v1/updates/android", headers=phone)
    assert body.status_code == 200 and body.headers["cache-control"] == "no-store"
    release = body.json()
    assert release["version"] == "0.9.0" and release["build"] == 412
    assert release["size"] == len(APK) and release["sha256"] == hashlib.sha256(APK).hexdigest()
    assert release["notes"] == "0.9.0: обновление по кнопке"
    assert release["url"] == "http://testserver/api/v1/updates/android/412"
    assert re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", release["pub_date"])
    assert "signature" not in release

    file = client.get("/api/v1/updates/android/412", headers=phone)
    assert file.status_code == 200 and file.content == APK
    assert file.headers["content-type"] == "application/vnd.android.package-archive"
    assert "attachment" in file.headers["content-disposition"] and "forgetmenot-0.9.0-412.apk" in file.headers[
        "content-disposition"]
    # Без входа — ничего: ни описания, ни файла.
    assert client.get("/api/v1/updates/android").status_code == 401
    assert client.get("/api/v1/updates/android/412").status_code == 401
    assert client.get("/api/v1/updates/android/411", headers=phone).status_code == 404
    # Недокачанного на диске не осталось.
    assert not any(releases_dir.joinpath(".incoming").iterdir())


def test_windows_release_carries_its_signature(client, phone, token):
    assert put(client, token, "windows", EXE, build=415).status_code == 422
    assert put(client, token, "windows", EXE, build=415, signature="not-a-signature").status_code == 422
    assert put(client, token, "windows", EXE, build=415, signature=base64.b64encode(b"x\ny").decode()).status_code == 422
    created = put(client, token, "windows", EXE, build=415, signature=SIGNATURE)
    assert created.status_code == 201, created.text
    release = client.get("/api/v1/updates/windows", headers=phone).json()
    # Так ответ читает программа обновления Tauri: version, notes, pub_date, url, signature.
    assert release["version"] == "0.9.0" and release["signature"] == SIGNATURE
    assert release["url"].endswith("/api/v1/updates/windows/415")
    file = client.get("/api/v1/updates/windows/415", headers=phone)
    assert file.status_code == 200 and file.content == EXE


@pytest.mark.parametrize("platform, body, version, build", [
    ("android", EXE, "0.9.0", 1),        # не APK
    ("windows", APK, "0.9.0", 1),        # не установщик
    ("android", APK, "0.9", 1),          # версия
    ("android", APK, "0.9.0-beta", 1),
    ("android", APK, "0.9.0", 0),        # сборка
    ("android", b"", "0.9.0", 1),        # пустой файл
])
def test_wrong_uploads_are_refused(client, token, platform, body, version, build, releases_dir):
    signature = SIGNATURE if platform == "windows" else None
    response = put(client, token, platform, body, version=version, build=build, signature=signature)
    assert response.status_code == 422, response.text
    assert not any(p.is_file() for p in releases_dir.rglob("*"))


def test_unknown_platform(client, token, phone):
    assert put(client, token, "ios").status_code == 404
    assert client.get("/api/v1/updates/ios", headers=phone).status_code == 404


def test_size_limits(client, token):
    # Больше обычного потолка запроса (64 КБ в проверках) — можно: у выкладки свой.
    assert put(client, token, body=APK + os.urandom(300 * 1024)).status_code == 201
    # Больше потолка выкладки (1 МБ в проверках) — нет.
    assert put(client, token, body=APK + os.urandom(1024 * 1024)).status_code == 413


def test_three_latest_builds_are_kept(client, phone, token, releases_dir, sql):
    for build in range(1, 6):
        assert put(client, token, body=APK + bytes([build]), version=f"0.9.{build}", build=build).status_code == 201
    builds = [row["build"] for row in sql.execute("select build from releases order by build").fetchall()]
    assert builds == [3, 4, 5]
    assert len(list(releases_dir.joinpath("android").iterdir())) == 3
    assert client.get("/api/v1/updates/android/1", headers=phone).status_code == 404
    assert client.get("/api/v1/updates/android", headers=phone).json()["build"] == 5


def test_same_build_again_replaces_it(client, phone, token, releases_dir):
    # Повтор сборки в Actions: номер тот же, файл новый — остаётся новый.
    assert put(client, token, body=APK + b"1", build=7).status_code == 201
    assert put(client, token, body=APK + b"2", build=7).status_code == 201
    files = list(releases_dir.joinpath("android").iterdir())
    assert len(files) == 1
    release = client.get("/api/v1/updates/android", headers=phone).json()
    assert release["sha256"] == hashlib.sha256(APK + b"2").hexdigest()
    assert client.get("/api/v1/updates/android/7", headers=phone).content == APK + b"2"


def test_status_command(client, token, capsys):
    from fmn import cli

    assert put(client, token).status_code == 201
    capsys.readouterr()
    cli.main(["release-status"])
    out = capsys.readouterr().out
    assert "android: 0.9.0 (сборка 412)" in out and token not in out
