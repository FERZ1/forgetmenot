# Развёртывание сервера forgetmenot

Инструкция рассчитана на чистую VPS с Ubuntu 24.04. После каждого шага есть
проверка — если она не прошла, дальше идти не нужно, проблема здесь.

Шагов девять, вместе с заказом сервера это примерно час. Как сервер устроен
с точки зрения безопасности — в [security.md](security.md).

---

## Шаг 1. Заказать VPS

Что брать: **2 vCPU, 4 ГБ RAM, 40 ГБ SSD, Ubuntu 24.04**. Этого хватает с
запасом — почти весь диск со временем уйдёт под вложения.

Обязательно: белый IP-адрес и открытые снаружи порты 80 и 443. Если провайдер
закрывает 80-й, Let's Encrypt не сможет выдать сертификат.

Сразу посмотрите в панели провайдера, делает ли он **снимки дисков** по
умолчанию. Снимок — это копия всего диска, вместе с базой и файлом ключа, и
хранится она не у вас. Если без них можно обойтись — выключите.

**Проверка.** Заходите по SSH: `ssh root@ВАШ_IP`.

---

## Шаг 2. Ключ, рабочий пользователь и закрытый SSH

### Сначала — ключ

Многие провайдеры выдают сервер со входом root по паролю. Если отключить
пароли, не положив ключ, дверь закроется изнутри. Проверьте:

```bash
cat ~/.ssh/authorized_keys
```

Пусто или «No such file» — ключа нет. Положите его с компьютера (PowerShell):

```powershell
ssh-keygen -t ed25519          # только если ключа ещё нет; Enter на все вопросы
type $env:USERPROFILE\.ssh\id_ed25519.pub | ssh root@ВАШ_IP "mkdir -p ~/.ssh && chmod 700 ~/.ssh && cat >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
```

**Проверка.** `ssh root@ВАШ_IP` пускает без пароля.

### Рабочий пользователь

Работать под root не нужно: любая ошибка под ним обходится дороже.

```bash
adduser fmn
usermod -aG sudo fmn
rsync --archive --chown=fmn:fmn ~/.ssh /home/fmn
```

### Закрыть вход по паролю и для root

На облачных образах Ubuntu рядом с основным конфигом лежит
`/etc/ssh/sshd_config.d/50-cloud-init.conf`, и в нём часто стоит
`PasswordAuthentication yes`. Этот файл читается раньше основного и побеждает,
поэтому правка самого `sshd_config` молча ничего не меняет. Свои настройки
кладём отдельным файлом, который читается первым:

```bash
sudo tee /etc/ssh/sshd_config.d/00-forgetmenot.conf > /dev/null <<'EOF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
EOF
sudo sshd -t && sudo systemctl restart ssh
```

`sshd -t` проверяет конфигурацию до перезапуска: с ошибкой в файле SSH не
перезапустится и не оставит вас снаружи.

**Проверка.**

```bash
sudo sshd -T | grep -iE '^(passwordauthentication|kbdinteractiveauthentication|permitrootlogin) '
```

Все три — `no`. Затем, **не закрывая текущую сессию**, войдите во второй как
`fmn`. Получилось — первую можно закрывать. Нет — вы всё ещё внутри и можете
удалить `00-forgetmenot.conf`.

---

## Шаг 3. Установить Docker

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker fmn
newgrp docker
```

**Проверка.** `docker run --rm hello-world` печатает «Hello from Docker!».

---

## Шаг 4. Направить домен

В панели управления доменом `programulsky.com` добавьте A-запись:

| Тип | Имя           | Значение     |
|-----|---------------|--------------|
| A   | `forgetmenot` | IP вашей VPS |

Если домен за проксирующим CDN, для **этого поддомена проксирование нужно
выключить** — иначе проверка Let's Encrypt не дойдёт до сервера.

**Проверка.** `dig +short forgetmenot.programulsky.com` возвращает IP вашей VPS.

---

## Шаг 5. Положить проект на сервер

Архив уже содержит git-репозиторий со всей историей, поэтому проще всего
залить его напрямую. С компьютера (PowerShell, из папки с архивом):

```powershell
scp .\forgetmenot-server-v0.2.0.tar.gz fmn@ВАШ_IP:~/
```

На сервере:

```bash
tar -xzf forgetmenot-server-v0.2.0.tar.gz && rm forgetmenot-server-v0.2.0.tar.gz
cd ~/forgetmenot
```

Когда появится репозиторий на GitHub, эту папку можно привязать к нему, ничего
не переустанавливая: `git remote add origin ...`, и дальше обновления идут через
`git pull`. Для закрытого репозитория серверу понадобится ключ развёртывания
(deploy key) только на чтение — ключ с правом записи на сервере держать не нужно.

**Проверка.** `ls` показывает `docker-compose.yml`, `Caddyfile`, папки `server`
и `deploy`; `git log --oneline` — два коммита.

---

## Шаг 6. Настройки и ключ шифрования

### Настройки

```bash
cp .env.example .env
chmod 600 .env
openssl rand -base64 24        # получившуюся строку — в POSTGRES_PASSWORD
nano .env
```

Заполните четыре строки: `PUBLIC_URL`, `DOMAIN`, `ACME_EMAIL`, `POSTGRES_PASSWORD`.

### Мастер-ключ

Все задачи в базе хранятся зашифрованными этим ключом. Он лежит отдельным
файлом, который видит только контейнер приложения — не в `.env` и не в базе.

```bash
mkdir -p secrets && chmod 700 secrets
openssl rand -base64 32 | sudo tee secrets/master.key > /dev/null
sudo chown 10001:10001 secrets/master.key
sudo chmod 400 secrets/master.key
```

`10001` — номер пользователя, от которого работает приложение внутри
контейнера. Файл доступен только ему.

> **Сразу сохраните копию ключа вне сервера** — в менеджер паролей или на
> бумагу:
>
> ```bash
> sudo cat secrets/master.key
> ```
>
> Если ключ потеряется, данные не вернуть ничем — ни доступом к базе, ни
> бэкапом. Бэкап без ключа — это набор случайных байт.

**Проверка.**

```bash
grep -c ЗАМЕНИТЕ_МЕНЯ .env        # должно быть 0
sudo ls -l secrets/master.key     # -r-------- 1 10001 10001 45 ...
```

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
curl -s https://forgetmenot.programulsky.com/health
docker compose exec api python -m fmn.cli key-info
```

Все четыре контейнера — `db`, `api`, `worker`, `proxy` — в состоянии `Up`.
Проверка живости отвечает `{"status":"ok"}`. Последняя команда показывает
отпечаток загруженного ключа — запишите его рядом с копией ключа: по нему
потом видно, тот ли ключ подложен.

---

## Шаг 8. Создать себе пользователя

Открытой регистрации нет: пользователь заводится командой.

```bash
docker compose exec api python -m fmn.cli create-user ColdPipa
```

Пароль спросят скрытым вводом дважды. **Минимум 12 символов.** Сразу
создаются четыре категории — уже зашифрованными: Основная работа, Магазин,
ВПН, Личное.

**Проверка.**

```bash
docker compose exec api python -m fmn.cli list-users
docker compose exec api python -m fmn.cli key-info     # «подходит»
```

---

## Шаг 9. Закрыть периметр

**Межсетевой экран** — наружу только SSH и веб:

```bash
sudo ufw allow OpenSSH
sudo ufw allow 80/tcp
sudo ufw allow 443/tcp
sudo ufw --force enable
```

> Docker открывает опубликованные порты **в обход ufw**. Для 80 и 443 это не
> важно — они и должны быть открыты. Но поэтому никогда не публикуйте в
> `docker-compose.yml` другие порты, особенно порт базы: ufw их не закроет.

**fail2ban** — против перебора SSH и перебора пароля в приложении:

```bash
sudo apt install -y fail2ban
sudo cp deploy/fail2ban/filter.d/forgetmenot-login.conf /etc/fail2ban/filter.d/
sudo cp deploy/fail2ban/jail.d/forgetmenot.conf /etc/fail2ban/jail.d/
sudo systemctl enable --now fail2ban
sudo systemctl restart fail2ban
```

Если проект лежит не в `/home/fmn/forgetmenot`, поправьте `logpath` в
`/etc/fail2ban/jail.d/forgetmenot.conf`.

**Автоматические обновления безопасности** — самый недооценённый пункт: чаще
всего серверы ломают не через приложение, а через забытую систему.

```bash
sudo apt install -y unattended-upgrades
sudo dpkg-reconfigure -plow unattended-upgrades
```

**Проверка.**

```bash
sudo ufw status
sudo fail2ban-client status forgetmenot-login    # jail существует, забанено 0
sudo fail2ban-regex ~/forgetmenot/logs/caddy/access.log /etc/fail2ban/filter.d/forgetmenot-login.conf
```

---

## Обновление сервера

```bash
cd ~/forgetmenot
git pull                       # или распаковать поверх новый архив
docker compose up -d --build
```

Миграции накатываются сами при старте контейнера `api`.

> **Переход с версии 0.1 на 0.2** включает шифрование. Миграция рассчитана на
> базу без задач и категорий: если в ней есть данные, сохранённые открытым
> текстом, сервер не стартует и в журнале `api` скажет об этом прямо. Если
> это проверочные данные — пересоздайте базу: `docker compose down -v`, затем
> шаги 6–8. Если настоящие — ничего не удаляйте.

---

## Резервная копия вручную

Автоматические бэкапы в Telegram — этап 6. Пока копия снимается так:

```bash
docker compose exec -T db pg_dump -U fmn fmn | gzip > fmn-$(date +%F).sql.gz
```

Содержимое задач в такой копии — только шифротекст. **Восстановить её можно
лишь с тем же мастер-ключом**, поэтому копия ключа вне сервера обязательна.

Восстановление на чистую базу:

```bash
gunzip -c fmn-2026-12-17.sql.gz | docker compose exec -T db psql -U fmn -d fmn
```

Проверять восстановление стоит хотя бы раз в квартал. Копия, которую ни разу
не разворачивали, копией не является.

---

## Если не заработало

| Что видно | Где смотреть |
|---|---|
| `api` перезапускается, в журнале «не найден файл мастер-ключа» | Шаг 6: файла `secrets/master.key` нет |
| `api` не стартует, «ключи в базе обёрнуты другим мастер-ключом» | Подложен не тот ключ. Сообщение называет оба отпечатка — найдите ключ с нужным |
| `api` не стартует, «Permission denied» на ключе | `sudo chown 10001:10001 secrets/master.key` |
| `api` не стартует, «записи, сохранённые до включения шифрования» | См. «Переход с версии 0.1 на 0.2» выше |
| `curl` возвращает 502 | `docker compose logs proxy` — скорее всего, не выдался сертификат |
| `/health` отвечает `"degraded"` | `docker compose logs db` и `docker compose logs api` |
| Вход отвечает 429 | Сработало ограничение перебора для вашего адреса. Подождите 15 минут или войдите с другого адреса |
| Вход отвечает 503 | Сервер в этот момент проверяет много паролей сразу. Повторите через несколько секунд |

Полные логи всех контейнеров: `docker compose logs --tail=200`.
