-- 0.5.1: регистрация из приложения. Попытки регистрации по адресам — для
-- ограничения частоты: аккаунты не заводятся скриптом сотнями. Хранятся сутки
-- (чистит обслуживание), логин не хранится вовсе.

create table registration_attempts (
    id  bigserial   primary key,
    ip  inet,
    ok  boolean     not null,
    at  timestamptz not null default now()
);

create index registration_attempts_ip_idx on registration_attempts (ip, at desc);
