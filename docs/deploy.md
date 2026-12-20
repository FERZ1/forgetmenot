# Развёртывание сервера forgetmenot

Инструкция для VPS на **Ubuntu 26.04** (на 24.04 работает так же). Проект
заливается на сервер архивом — GitHub для развёртывания не нужен. Как сервер
устроен с точки зрения безопасности — в [security.md](security.md).

После каждого шага есть проверка. Не прошла — дальше не идти, проблема здесь.

| Шаг | Что | Где |
|---|---|---|
| 1 | Обновить систему | сервер, root |
| 2 | Ключ, пользователь `fmn`, закрыть SSH | ПК и сервер |
| 3 | Направить домен | панель домена |
| 4 | Подкачка | сервер |
| 5 | Docker | сервер |
| 6 | Залить проект | ПК → сервер |
| 7 | Настройки и мастер-ключ | сервер |
| 8 | Запуск | сервер |
| 9 | Пользователь приложения | сервер |
| 10 | Закрыть периметр | сервер |

Начиная с шага 3 все команды выполняются на сервере под пользователем `fmn`.

---

## Шаг 1. Обновить систему

Под root, сразу после выдачи сервера:

```bash
apt update && apt full-upgrade -y
reboot
```

Если при обновлении спросит про файл конфигурации — оставлять текущую версию
(«keep the local version»).

Заодно в панели провайдера посмотрите две вещи:

* **Свой файрвол у провайдера.** Если он есть, в нём должны быть открыты 22, 80
  и 443. Иначе Let's Encrypt не выдаст сертификат.
* **Снимки дисков.** Снимок — копия всего диска, вместе с базой и файлом ключа,
  и хранится она не у вас. Если без них можно обойтись — выключите.

**Проверка.** После перезагрузки сервер пускает по SSH, а `grep PRETTY_NAME /etc/os-release`
показывает Ubuntu 26.04.

---

## Шаг 2. Ключ, пользователь `fmn`, закрыть SSH

### Ключ (на ПК, PowerShell)

```powershell
Test-Path $env:USERPROFILE\.ssh\id_ed25519.pub      # False — ключа нет, создать:
ssh-keygen -t ed25519 -C "forgetmenot"              # фразу-пароль лучше задать
type $env:USERPROFILE\.ssh\id_ed25519.pub | ssh root@ВАШ_IP "mkdir -p ~/.ssh && chmod 700 ~/.ssh && tr -d '\r' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
```

`tr -d '\r'` убирает виндовые переводы строк, которые иногда портят ключ.

### Пользователь (на сервере, под root)

```bash
adduser fmn
usermod -aG sudo fmn
install -d -m 700 -o fmn -g fmn /home/fmn/.ssh
install -m 600 -o fmn -g fmn ~/.ssh/authorized_keys /home/fmn/.ssh/authorized_keys
```

Пароль, который спросит `adduser`, нужен для `sudo` — длинный.

### Закрыть вход по паролю и для root (на сервере, под root)

На облачных образах Ubuntu лежит `/etc/ssh/sshd_config.d/50-cloud-init.conf`
с `PasswordAuthentication yes`. Он читается раньше основного конфига и
побеждает, поэтому свои настройки кладём файлом, который читается первым:

```bash
tee /etc/ssh/sshd_config.d/00-forgetmenot.conf > /dev/null <<'EOF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
EOF
sshd -t && systemctl restart ssh
```

**Проверка.** На сервере:

```bash
sudo sshd -T | grep -iE '^(passwordauthentication|kbdinteractiveauthentication|permitrootlogin) '
```

Все три — `no`. С ПК, **не закрывая старую сессию**: `ssh fmn@ВАШ_IP` пускает
по ключу, `ssh root@ВАШ_IP` отвечает `Permission denied (publickey)`. Если вход
как `fmn` не работает — в старой сессии удалите `00-forgetmenot.conf`.

Дальше всё — под `fmn`.

---

## Шаг 3. Направить домен

Делается первым из оставшегося: запись расходится по интернету не мгновенно,
и пусть расходится, пока вы ставите остальное.

В панели управления доменом `programulsky.com` добавьте A-запись:

| Тип | Имя           | Значение     |
|-----|---------------|--------------|
| A   | `forgetmenot` | IP вашей VPS |

Если домен за проксирующим CDN (оранжевое облако в Cloudflare и подобное), для
**этого поддомена проксирование выключить** — иначе Caddy не получит сертификат.

**Проверка** (можно позже, перед шагом 8):

```bash
getent hosts forgetmenot.programulsky.com
```

Должен вернуться IP вашей VPS.

---

## Шаг 4. Подкачка

Памяти на сервере 3,2 ГиБ, а без подкачки при нехватке памяти ядро просто
убивает процессы. Два гигабайта подкачки — страховка.

```bash
swapon --show                       # пусто — подкачки нет, создаём:
sudo fallocate -l 2G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
echo 'vm.swappiness=10' | sudo tee /etc/sysctl.d/99-swappiness.conf
sudo sysctl -p /etc/sysctl.d/99-swappiness.conf
```

`swappiness=10` — уходить в подкачку только когда память действительно
кончается.

Контейнеру приложения подкачка запрещена в `docker-compose.yml`: он держит в
памяти мастер-ключ и видит расшифрованные задачи, и на диск это попадать не
должно.

**Проверка.** `free -h` показывает строку `Swap` на 2,0 ГиБ.

---

## Шаг 5. Docker

Ставится из официального репозитория Docker — Ubuntu 26.04 в нём поддерживается.
Команды взяты из документации Docker.

```bash
sudo apt update
sudo apt install -y ca-certificates curl
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc

sudo tee /etc/apt/sources.list.d/docker.sources > /dev/null <<EOF
Types: deb
URIs: https://download.docker.com/linux/ubuntu
Suites: $(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}")
Components: stable
Architectures: $(dpkg --print-architecture)
Signed-By: /etc/apt/keyrings/docker.asc
EOF

sudo apt update
sudo apt install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo usermod -aG docker fmn
```

Затем **выйдите и войдите заново** — членство в группе `docker` подхватится
только в новой сессии.

Группа `docker` равна правам root: кто в ней состоит, управляет сервером
целиком. Для единственного администратора это нормально — у `fmn` и так есть
`sudo`. Других пользователей в неё не добавляйте.

**Проверка.**

```bash
docker run --rm hello-world       # «Hello from Docker!»
docker compose version            # версия Compose, без ошибки
```

---

## Шаг 6. Залить проект

На ПК, в PowerShell, из папки, куда скачан архив (обычно «Загрузки»):

```powershell
cd $env:USERPROFILE\Downloads
scp .\forgetmenot-deploy.tar.gz fmn@ВАШ_IP:~/
```

На сервере:

```bash
cd ~
tar -xzf forgetmenot-deploy.tar.gz && rm forgetmenot-deploy.tar.gz
cd ~/forgetmenot
```

В архиве — весь git-репозиторий с историей. Когда появится репозиторий на
GitHub, эту папку можно будет привязать к нему, ничего не переустанавливая.

**Проверка.**

```bash
ls                       # docker-compose.yml, Caddyfile, deploy, docs, server
git log --oneline        # коммиты, верхний — от 17 декабря
```

---

## Шаг 7. Настройки и мастер-ключ

### Настройки

```bash
cd ~/forgetmenot
cp .env.example .env
chmod 600 .env
openssl rand -base64 24        # получившуюся строку — в POSTGRES_PASSWORD
nano .env
```

Заполните четыре строки: `PUBLIC_URL`, `DOMAIN`, `ACME_EMAIL`, `POSTGRES_PASSWORD`.
Почта нужна Let's Encrypt, чтобы предупредить, если сертификат перестанет
продлеваться.

Регистрация из приложения открыта (`REGISTRATION_OPEN=1`): кто знает адрес
сервера, может завести себе учётную запись с первого экрана приложения.
Закрыть — поставить `0`; тогда пользователей заводите только вы, командой.

### Мастер-ключ

Все задачи в базе хранятся зашифрованными этим ключом. Он лежит отдельным
файлом, который видит только контейнер приложения, — не в `.env` и не в базе.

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
> бэкапом. Бэкап без ключа — набор случайных байт.

**Проверка.**

```bash
grep -c ЗАМЕНИТЕ_МЕНЯ .env        # 0
sudo ls -l secrets/master.key     # -r-------- 1 10001 10001 45 ...
```

---

## Шаг 8. Запуск

Перед запуском убедитесь, что домен уже указывает на сервер
(`getent hosts forgetmenot.programulsky.com`) — иначе Caddy не получит
сертификат и будет пробовать снова.

```bash
cd ~/forgetmenot
docker compose up -d --build
```

Первый запуск занимает несколько минут: собирается образ, поднимается база,
накатываются миграции, Caddy получает сертификат.

**Проверка.**

```bash
docker compose ps                                          # db, api, worker, telegram, proxy — Up
curl -s https://forgetmenot.programulsky.com/health        # {"status":"ok"}
docker compose exec api python -m fmn.cli key-info         # отпечаток ключа
```

Отпечаток из последней команды запишите рядом с копией ключа: по нему потом
видно, тот ли ключ подложен.

---

## Шаг 9. Пользователь приложения

Пользователя можно завести прямо из приложения — первый экран, «Регистрация»
(с версии 0.5.1, если регистрация не закрыта), — или командой на сервере:

```bash
docker compose exec api python -m fmn.cli create-user ColdPipa
```

Пароль спросят скрытым вводом дважды. **Минимум 12 символов.** Стартовых
категорий нет — их заводят в приложении.

Остальные команды для пользователей:

```bash
docker compose exec api python -m fmn.cli passwd ColdPipa        # новый пароль; все устройства выйдут
docker compose exec api python -m fmn.cli disable-user ЛОГИН     # закрыть вход, выкинуть устройства
docker compose exec api python -m fmn.cli enable-user ЛОГИН      # вернуть
```

Сбросить забытый пароль можно **только** командой `passwd`: писем нет.

**Проверка.**

```bash
docker compose exec api python -m fmn.cli list-users       # ваш логин в списке
docker compose exec api python -m fmn.cli key-info         # «подходит»
```

И вход целиком — с ПК, через HTTPS, сертификат и всю цепочку (PowerShell):

```powershell
$pass = Read-Host "Пароль" -AsSecureString
$body = @{ login = "ColdPipa"; password = [Net.NetworkCredential]::new("", $pass).Password; device_name = "check" } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "https://forgetmenot.programulsky.com/api/v1/auth/login" -ContentType "application/json" -Body ([Text.Encoding]::UTF8.GetBytes($body))
Remove-Variable pass, body
```

Пароль спрашивается скрытым вводом, а не пишется в команду: всё, что набрано
в командной строке, PowerShell навсегда сохраняет в истории на диске.

В ответе — `token` и ваш профиль. Устройство «check», созданное этой
проверкой, само перестанет действовать через 90 дней без обращений.

---

## Шаг 10. Закрыть периметр

### Межсетевой экран

```bash
sudo ufw allow OpenSSH
sudo ufw allow 80/tcp
sudo ufw allow 443/tcp
sudo ufw --force enable
```

`OpenSSH` разрешается **до** включения — иначе ufw отрежет текущую сессию.

> Docker открывает опубликованные порты **в обход ufw** — это прямо сказано в
> его документации. Для 80 и 443 это не важно: они и должны быть открыты. Но
> поэтому никогда не публикуйте в `docker-compose.yml` другие порты, особенно
> порт базы: ufw их не закроет.

### fail2ban

Против перебора SSH и перебора пароля в приложении. Журнал Caddy, который он
читает, появляется после первых запросов — к этому шагу он уже есть.

```bash
ls -l ~/forgetmenot/logs/caddy/access.log
sudo apt install -y fail2ban
sudo cp ~/forgetmenot/deploy/fail2ban/filter.d/forgetmenot-login.conf /etc/fail2ban/filter.d/
sudo cp ~/forgetmenot/deploy/fail2ban/jail.d/forgetmenot.conf /etc/fail2ban/jail.d/
sudo systemctl enable fail2ban
sudo systemctl restart fail2ban
```

Бан ставится через iptables в цепочку `DOCKER-USER`: порты публикует Docker, и
его трафик идёт мимо обычной цепочки. Действие бана в `forgetmenot.conf` не
меняйте на nftables — Docker поддерживает только правила через iptables.

### Обновления безопасности

Самый недооценённый пункт: чаще всего серверы ломают не через приложение, а
через забытую систему.

```bash
sudo apt install -y unattended-upgrades
sudo dpkg-reconfigure -plow unattended-upgrades       # ответить «Yes»
```

**Проверка.**

```bash
sudo ufw status                                       # 22, 80, 443 — ALLOW
sudo fail2ban-client status                           # в списке sshd и forgetmenot-login
sudo fail2ban-client status forgetmenot-login         # Currently banned: 0
cat /etc/apt/apt.conf.d/20auto-upgrades               # обе строки со значением "1"
```

Готово.

---

## Telegram (по желанию, с 0.6.0)

Сервер может сам присылать в Telegram напоминания о задачах и платежах с
кнопками «Готово» и «Оплачено», утреннюю сводку и просроченные платежи. Для
этого нужен бот — свой, отдельный от любых других.

**1. Токен бота.** Если платёжный бот уже есть — берите **его** токен: чат с
ним останется тем же. Найти токен: [@BotFather](https://t.me/BotFather) →
`/mybots` → бот → **API Token**. Если бота нет — `/newbot` там же.

**2. Один токен — один процесс.** Если этот токен ещё работает в старом
платёжном боте, сначала выгрузите из него данные (`/export` — придут два
CSV-файла, сохраните их на ПК) и остановите его на том сервере, где он стоит:

```bash
# если бот ставился через Docker (папка /root/payments-bot)
cd /root/payments-bot && docker compose down

# если через systemd (папка /opt/payments-bot)
sudo systemctl disable --now payments-bot
```

Папку старого бота пока не удаляйте — это его архив.

**3. Отдать токен серверу** (на сервере forgetmenot):

```bash
cd ~/forgetmenot
docker compose exec api python -m fmn.cli telegram-token
```

Токен спросят скрытым вводом — вставьте его правой кнопкой мыши и нажмите
Enter; на экране он не появится и в историю команд не попадёт. В базе он
хранится зашифрованным мастер-ключом, в `.env` его нет.

**Проверка.**

```bash
docker compose logs telegram --tail 20                     # «бот @имя_бота запущен»
docker compose exec api python -m fmn.cli telegram-status  # имя бота и кто подключён
```

**4. Подключить себя** — в приложении: Настройки → Telegram → «Подключить
Telegram». Откроется Telegram с ботом; нажмите **«Запустить»** (Start) — бот
ответит «Готово: уведомления forgetmenot для … будут приходить сюда». Что
присылать (платежи, напоминания задач, утреннюю сводку) и во сколько сводка —
там же, в настройках приложения.

**5. Перенести платежи из старого бота** — в программе на ПК: Настройки →
«Перенос из платёжного бота» → «Выбрать файлы…» → оба CSV из `/export`.
Повторный перенос дублей не создаёт. После переноса удалите эти CSV из
«Загрузок» и из чата с ботом: это открытые файлы со всеми суммами.

Сменить токен — та же команда `telegram-token`; убрать совсем —
`telegram-token --clear`. Что именно видит Telegram и как это защищено — в
[security.md](security.md#telegram-этап-6).

---

## Обновление сервера

Сервер забирает код прямо с GitHub. Для этого у него свой ключ только на
чтение: даже если VPS взломают, в репозиторий с него ничего не записать.

### Один раз: ключ развёртывания (на сервере, под `fmn`)

```bash
ssh-keygen -t ed25519 -f ~/.ssh/forgetmenot_deploy -N "" -C "forgetmenot VPS, только чтение"
cat ~/.ssh/forgetmenot_deploy.pub
```

Строку, которую вывела вторая команда (начинается с `ssh-ed25519`), добавить на
github.com: репозиторий → **Settings** → **Deploy keys** → **Add deploy key**.
Title — `VPS`, Key — эта строка, галочку **Allow write access** **не** ставить.

Дальше на сервере:

```bash
cat >> ~/.ssh/config <<'EOF'
Host github-forgetmenot
    HostName github.com
    User git
    IdentityFile ~/.ssh/forgetmenot_deploy
    IdentitiesOnly yes
EOF
chmod 600 ~/.ssh/config

ssh -T github-forgetmenot
```

Последняя команда спросит, доверять ли github.com. Отпечаток должен быть
`SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU` — тогда `yes`. Ответ
«successfully authenticated, but GitHub does not provide shell access» значит,
что всё в порядке.

Привязать папку проекта к GitHub:

```bash
cd ~/forgetmenot
git status --short                 # должно быть пусто: сервер правок в коде не держит
git remote remove origin 2>/dev/null
git remote add origin github-forgetmenot:FERZ1/forgetmenot.git
git fetch origin
git branch --set-upstream-to=origin/main main
```

### Каждое обновление

```bash
cd ~/forgetmenot
git pull --ff-only
docker compose up -d --build
docker compose logs api --tail 20
```

В журнале `api` — «применяю миграцию …», если в обновлении она есть, и
«Application startup complete». `.env`, `secrets/` и `logs/` в репозиторий не
попадают, поэтому обновление их не трогает. Миграции накатываются сами при
старте контейнера `api`.

**Проверка.** `curl -s https://ВАШ_ДОМЕН/health` → `{"status":"ok"}`.

Если в обновлении поменялся `Caddyfile` (так было на этапе 4: файлы вложений
до 25 МБ; на этапе 5: ссылка календаря не пишется в журнал), прокси
перечитывает его отдельной командой — сам он изменений файла не замечает:

```bash
docker compose exec -w /etc/caddy proxy caddy reload --config /etc/caddy/Caddyfile
```

**Что ещё меняет обновление до этапа 4.** Миграция `0004` добавляет к
категориям ревизии, а к вложениям — отпечаток и отметку о загрузке. Заодно
она убирает стартовые категории, которые сервер раньше заводил новому
пользователю сам, — но только пустые: категория, в которой есть хоть одна
запись, остаётся. Файлы вложений ложатся в новый том `attachments` (он
создаётся сам). Место под файлы одного пользователя — `ATTACHMENTS_QUOTA_MB`
в `.env` (по умолчанию 4096, строчку можно не добавлять).

**Что меняет обновление до этапа 5.** Миграция `0005` добавляет к ленте
календаря адрес, с которого её забирали последний раз. Повторы хранятся внутри
зашифрованной записи — новых таблиц нет. Часовой пояс для повторов (Москва)
берётся из пакета `tzdata`, закреплённого в зависимостях, — от часовых поясов
системы сервер не зависит. Лента календаря выключена, пока её не включат в
приложении; `Caddyfile` после обновления нужно перечитать (команда выше) —
иначе ссылка ленты окажется в журнале прокси.

**Что меняет обновление до 0.5.1.** Миграция `0006` добавляет журнал попыток
регистрации (адрес, результат и время — без логинов; хранится сутки).
Регистрация из приложения включается сразу: строчки `REGISTRATION_OPEN` в
`.env` можно не добавлять. Закрыть её — `REGISTRATION_OPEN=0` в `.env` и
`docker compose up -d`. С одного адреса — не больше 10 регистраций в час
(`REGISTRATION_ATTEMPTS_PER_HOUR`). Появились команды `disable-user` и
`enable-user` (шаг 9). `Caddyfile` не менялся — перечитывать не нужно.

**Что меняет обновление до 0.6.0.** Миграция `0007` добавляет таблицы для
Telegram: зашифрованный токен бота, подключённые чаты, настройки и отметки
«что уже отправлено». Суммы платежей и трат хранятся внутри зашифрованной
записи — отдельных таблиц для них нет. Появился контейнер `telegram`:
`docker compose up -d --build` поднимет его сам; пока токен бота не задан, он
просто ждёт (в журнале — «токен бота не задан»). Как задать токен и перенести
платёжного бота — раздел «Telegram» выше. Новые команды — `telegram-token` и
`telegram-status`. `Caddyfile` не менялся — перечитывать не нужно: сервис сам
забирает обновления у Telegram, входящих соединений нет.

---

## Резервная копия вручную

Автоматические бэкапы отложены. Пока копия снимается так:

```bash
docker compose exec -T db pg_dump -U fmn fmn | gzip > fmn-$(date +%F).sql.gz
```

Содержимое задач в такой копии — только шифротекст. **Восстановить её можно
лишь с тем же мастер-ключом.**

Файлы вложений лежат не в базе, а в томе `attachments` (тоже зашифрованные
тем же ключом). Их копия:

```bash
docker run --rm -v forgetmenot_attachments:/data:ro -v "$PWD":/backup alpine \
  tar czf /backup/attachments-$(date +%F).tar.gz -C /data .
```

Имя тома — папка проекта плюс `_attachments`; посмотреть точное — `docker volume ls`.

Восстановление на чистую базу:

```bash
gunzip -c fmn-2026-12-17.sql.gz | docker compose exec -T db psql -U fmn -d fmn
docker compose exec api python -m fmn.cli reset-sync
```

Вторая команда обязательна: копия старше того, что лежит на устройствах. После
неё каждое устройство при следующей синхронизации заново выгрузит свою полную
копию, и всё, что менялось после снятия копии, вернётся на сервер. Совпавшее
сходится молча; запись, которая на устройстве и на сервере разная, придёт на
устройство на выбор (обе версии, с временем правки) — устройство со старыми
данными не затрёт молча более свежие правки другого.

Проверять восстановление стоит хотя бы раз в квартал. Копия, которую ни разу
не разворачивали, копией не является.

---

## Если не заработало

| Что видно | Где смотреть |
|---|---|
| `ssh fmn@...` не пускает после шага 2 | В старой сессии root: `rm /etc/ssh/sshd_config.d/00-forgetmenot.conf && systemctl restart ssh` |
| `docker: permission denied` | После `usermod -aG docker` не перезашли в сессию |
| `api` перезапускается, «не найден файл мастер-ключа» | Шаг 7: нет `secrets/master.key` |
| `api` не стартует, «Permission denied» на ключе | `sudo chown 10001:10001 secrets/master.key` |
| `api` не стартует, «ключи в базе обёрнуты другим мастер-ключом» | Подложен не тот ключ. Сообщение называет оба отпечатка |
| `curl` возвращает ошибку сертификата или 502 | `docker compose logs proxy`: домен ещё не указывает на сервер или 80-й порт закрыт у провайдера |
| `/health` отвечает `"degraded"` | `docker compose logs db` и `docker compose logs api` |
| Вход отвечает 429 | Сработало ограничение перебора для вашего адреса. Подождите 15 минут |
| Вход отвечает 503 | Сервер в этот момент проверяет много паролей сразу. Повторите через несколько секунд |
| fail2ban: «Have not found any log file» | Журнала Caddy ещё нет — сделайте любой запрос к сайту и перезапустите fail2ban |
| Приложение: «Telegram на сервере не настроен» | Не задан токен бота (`telegram-token`) или сервис ещё не запустился: `docker compose logs telegram` |
| `logs telegram`: «этот токен уже опрашивает другой процесс» | Старый бот с тем же токеном ещё работает — остановите его (раздел «Telegram») |
| `logs telegram`: «бот не запустился (неверный токен?)» | Токен с опечаткой или отозван в @BotFather — задайте заново `telegram-token` |
| Бот отвечает «Ссылка устарела» | Ссылка подключения живёт 15 минут и срабатывает один раз — нажмите «Подключить» в приложении ещё раз |

Полные логи всех контейнеров: `docker compose logs --tail=200`.
