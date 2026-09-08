# Развёртывание сервера forgetmenot

Инструкция рассчитана на чистую VPS с Ubuntu 24.04. После каждого шага есть
проверка — если она не прошла, дальше идти не нужно, проблема здесь.

Всего шагов девять, вместе с заказом сервера это примерно час.

---

## Шаг 1. Заказать VPS

Что брать: **2 vCPU, 4 ГБ RAM, 40 ГБ SSD, Ubuntu 24.04**. Этого хватает с
запасом в несколько раз — почти весь диск со временем уйдёт под вложения.

Обязательно: белый IP-адрес и открытые снаружи порты 80 и 443. Если провайдер
закрывает 80-й, Let's Encrypt не сможет выдать сертификат.

**Проверка.** Заходите по SSH:

```bash
ssh root@ВАШ_IP
```

---

## Шаг 2. Завести рабочего пользователя

Работать под root не нужно: любая ошибка под ним обходится дороже.

```bash
adduser fmn
usermod -aG sudo fmn
rsync --archive --chown=fmn:fmn ~/.ssh /home/fmn
```

Затем отключите вход по паролю — перебор SSH-паролей начнётся в первые же часы
после того, как сервер появится в интернете:

```bash
sudo sed -i 's/^#*PasswordAuthentication.*/PasswordAuthentication no/' /etc/ssh/sshd_config
sudo sed -i 's/^#*PermitRootLogin.*/PermitRootLogin no/' /etc/ssh/sshd_config
sudo systemctl restart ssh
```

**Проверка.** Не закрывая текущую сессию, откройте вторую и войдите как `fmn`.
Если получилось — первую можно закрывать. Если нет — вы всё ещё внутри и можете
всё вернуть.

---

## Шаг 3. Установить Docker

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker fmn
newgrp docker
```

**Проверка.**

```bash
docker run --rm hello-world
```

Должно напечатать «Hello from Docker!».

---

## Шаг 4. Направить домен

В панели управления доменом `programulsky.com` добавьте A-запись:

| Тип | Имя           | Значение   |
|-----|---------------|------------|
| A   | `forgetmenot` | IP вашей VPS |

Если домен спрятан за проксирующим CDN (оранжевое облако в Cloudflare и
подобное), для **этого поддомена проксирование нужно выключить**. Иначе Caddy
не сможет получить сертификат: проверка Let's Encrypt не дойдёт до сервера.

**Проверка.** С любой машины:

```bash
dig +short forgetmenot.programulsky.com
```

Должен вернуться IP вашей VPS. Записи расходятся по интернету не мгновенно —
если пусто, подождите несколько минут.

---

## Шаг 5. Забрать проект

```bash
sudo apt update && sudo apt install -y git
git clone ВАШ_РЕПОЗИТОРИЙ forgetmenot
cd forgetmenot
```

**Проверка.** `ls` показывает `docker-compose.yml`, `Caddyfile`, папку `server`.

---

## Шаг 6. Заполнить настройки

```bash
cp .env.example .env
openssl rand -base64 24        # получившуюся строку — в POSTGRES_PASSWORD
nano .env
```

Заполните четыре строки:

```
PUBLIC_URL=https://forgetmenot.programulsky.com
DOMAIN=forgetmenot.programulsky.com
ACME_EMAIL=ваша@почта
POSTGRES_PASSWORD=строка_из_openssl
```

Файл `.env` в репозиторий не попадает и остаётся только на сервере.

**Проверка.**

```bash
grep -c ЗАМЕНИТЕ_МЕНЯ .env
```

Должно вывести `0`.

---

## Шаг 7. Запустить

```bash
docker compose up -d --build
```

Первый запуск занимает несколько минут: собирается образ, поднимается база,
накатываются миграции, Caddy получает сертификат.

**Проверка.**

```bash
docker compose ps
```

Все четыре контейнера — `db`, `api`, `worker`, `proxy` — в состоянии `Up`.
Затем:

```bash
curl -s https://forgetmenot.programulsky.com/health
```

Ответ вида `{"status":"ok","database":true,...}`. Если пришёл `502` — Caddy ещё
получает сертификат, подождите минуту. Если `503` с `"database":false` —
смотрите логи базы: `docker compose logs db`.

---

## Шаг 8. Создать себе пользователя

Открытой регистрации в forgetmenot нет: пользователь заводится командой.

```bash
docker compose exec api python -m fmn.cli create-user ColdPipa
```

Пароль спросят скрытым вводом дважды. Минимум восемь символов.

**Проверка.**

```bash
docker compose exec api python -m fmn.cli list-users
```

Ваш логин в списке, устройств `0`, записей `0`. Сразу создаются четыре
категории: Основная работа, Магазин, ВПН, Личное.

Теперь можно проверить вход целиком:

```bash
curl -s -X POST https://forgetmenot.programulsky.com/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"login":"ColdPipa","password":"ваш_пароль","device_name":"проверка"}'
```

В ответе должен прийти `token`. Это и есть то, что приложение сохранит у себя
после первого входа.

---

## Шаг 9. Закрыть периметр

Межсетевой экран — наружу только SSH и веб:

```bash
sudo ufw allow OpenSSH
sudo ufw allow 80/tcp
sudo ufw allow 443/tcp
sudo ufw --force enable
```

fail2ban против перебора SSH:

```bash
sudo apt install -y fail2ban
sudo systemctl enable --now fail2ban
```

Автоматические обновления безопасности — самый недооценённый пункт: чаще всего
сервера ломают не через приложение, а через забытую систему.

```bash
sudo apt install -y unattended-upgrades
sudo dpkg-reconfigure -plow unattended-upgrades
```

**Проверка.**

```bash
sudo ufw status
sudo systemctl is-active fail2ban
```

---

## Обновление сервера

```bash
cd forgetmenot
git pull
docker compose up -d --build
```

Миграции накатываются сами при старте контейнера `api`. Данные в томах
`db-data` и `attachments` переживают пересборку.

---

## Резервная копия вручную

Автоматические бэкапы в Telegram — этап 6. Пока копия снимается так:

```bash
docker compose exec -T db pg_dump -U fmn fmn | gzip > fmn-$(date +%F).sql.gz
```

Восстановление на чистую базу:

```bash
gunzip -c fmn-2026-09-08.sql.gz | docker compose exec -T db psql -U fmn -d fmn
```

Проверять восстановление стоит хотя бы раз в квартал. Копия, которую ни разу не
разворачивали, копией не является.

---

## Если не заработало

| Что видно | Где смотреть |
|---|---|
| `curl` возвращает 502 | `docker compose logs proxy` — скорее всего, не выдался сертификат: проверьте A-запись и что 80-й порт открыт |
| `/health` отвечает `"database": false` | `docker compose logs db` и `docker compose logs api` |
| `api` перезапускается по кругу | `docker compose logs api` — чаще всего опечатка в `.env` |
| Вход отвечает 429 | Сработало ограничение перебора. Подождите 15 минут или поднимите `LOGIN_MAX_FAILURES` |
| Сертификат не продлевается | Письмо придёт на `ACME_EMAIL`. Обычно причина — закрылся 80-й порт |

Полные логи всех контейнеров сразу:

```bash
docker compose logs --tail=200
```
