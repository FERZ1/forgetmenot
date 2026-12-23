-- 0.9.0: обновление приложений по кнопке «Установить».
--
-- Сервер — канал выпусков: GitHub Actions после сборки выкладывает сюда APK и
-- установщик для Windows, устройства забирают их со своим токеном. Сами файлы
-- лежат на диске (том releases), здесь — только их описание.
--
-- Подлинность проверяют устройства, а не сервер: Android ставит обновление,
-- только если оно подписано тем же ключом, что и установленное приложение;
-- программа для Windows — только если подпись обновления сходится с открытым
-- ключом, зашитым в неё при сборке. Захваченный сервер подсунуть чужой файл не
-- сможет — только старый или никакой.

-- Токен выкладки — один на сервер, только хешем (как токены устройств). Задаётся
-- командой fmn release-token, сам токен живёт в секретах GitHub.
create table release_upload (
    id         smallint    primary key default 1 check (id = 1),
    token_hash text        not null,
    created_at timestamptz not null default now()
);

create table releases (
    platform    text        not null check (platform in ('android', 'windows')),
    -- Номер сборки — число коммитов в main: растёт с каждым выпуском.
    build       integer     not null check (build > 0),
    version     text        not null check (version ~ '^[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,6}$'),
    file_name   text        not null check (file_name ~ '^[0-9]+-[0-9a-f]{16}\.(apk|exe)$'),
    size_bytes  bigint      not null check (size_bytes > 0),
    sha256      text        not null check (sha256 ~ '^[0-9a-f]{64}$'),
    -- Подпись обновления Windows (файл .sig от tauri build). Без неё программа
    -- обновление не поставит, поэтому и сервер его не примет.
    signature   text        check (signature is null or length(signature) <= 4096),
    notes       text        not null default '' check (length(notes) <= 2000),
    uploaded_at timestamptz not null default now(),
    primary key (platform, build),
    check (platform <> 'windows' or signature is not null)
);
