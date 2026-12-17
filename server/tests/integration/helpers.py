"""Помощники интеграционных проверок."""

from __future__ import annotations

PASSWORD = "очень-длинный-пароль-1"


def login(test_client, login_name: str, password: str = PASSWORD, device: str = "проверка"):
    return test_client.post(
        "/api/v1/auth/login",
        json={"login": login_name, "password": password, "device_name": device, "platform": "other"},
    )


def auth_headers(test_client, login_name: str, password: str = PASSWORD) -> dict[str, str]:
    response = login(test_client, login_name, password)
    assert response.status_code == 200, response.text
    return {"Authorization": f"Bearer {response.json()['token']}"}
