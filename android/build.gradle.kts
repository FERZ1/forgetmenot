// Версии подобраны как проверенная связка: AGP 8.7 + Kotlin 2.0.21 + KSP для Room.
// Обновлять вместе и только с прогоном сборки — по отдельности они легко ломают друг друга.
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.25" apply false
}
