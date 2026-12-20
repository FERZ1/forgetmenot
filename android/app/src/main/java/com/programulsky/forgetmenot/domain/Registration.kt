package com.programulsky.forgetmenot.domain

/**
 * Правила регистрации из приложения (0.5.1) — те же, что у сервера
 * (server/fmn/api/auth.py, LOGIN_RE; server/fmn/security.py, check_policy) и у
 * компьютера. Проверяются ещё до отправки: писем нет, а сбросить пароль можно
 * только на сервере.
 */
object Registration {
    const val MIN_PASSWORD = 12
    const val MAX_LOGIN = 32

    private val LOGIN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{2,31}")

    /** Латиница, цифры, точка, дефис и подчёркивание; от 3 до 32 знаков, первый — буква или цифра. */
    fun validLogin(login: String): Boolean = LOGIN.matches(login)

    /** Длина в символах, как её считает сервер: эмодзи — один символ, а не два. */
    fun longEnough(password: String): Boolean = password.codePointCount(0, password.length) >= MIN_PASSWORD
}
