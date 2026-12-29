# DictNote

Офлайн-диктовка и расшифровка речи для Windows и Android: говорил — текст печатается;
дал аудиофайл (диктофон, mp3, mp4…) — получил текст с таймкодами.
Полностью локально: аудио никуда не отправляется, ~75 языков,
недостающие модели качаются один раз (30–40 МБ).

**Скачать**: [Releases](../../releases/latest) — `DictNote-setup-1.4.exe` (Windows)
или `DictNote-1.4-android.apk` (Android).

## Возможности
- Диктовка в реальном времени (кнопка «● Начать» / «■ Стоп»), автосохранение текста
- Расшифровка аудиофайлов: wav нативно, остальное через ffmpeg (можно поставить из приложения одной кнопкой)
- Автоопределение языка + список из ~75 языков с показателем точности (WER); нескачанные — серые со «↓», Ctrl+выбор — скачать
- Таймкоды абзацев в расшифровках файлов (в диктовке — по желанию в настройках)
- Выбор микрофона из списка, корректная реакция на отключение устройства
- Работает на Windows 7+ без установки (.NET Framework 4.8 уже в системе), 40 МБ с русским языком в комплекте

## Android
`android/` — версия для Android 8+ (arm64). Foreground-сервис (диктовка живёт при
свёрнутом приложении), фоновая докачка моделей, «не будить экран», выбор источника
звука (микрофон / системный звук на rooted), скачивание моделей с зеркала.
Сборка без Gradle: Rust-JNI (`jni/`, `cargo build --release --target aarch64-linux-android`)
+ `javac`/`d8`/`aapt2`, скрипт `android/build.sh`. Модели для assets — из
`assets/models/` (в git только `packs.json`, .tzf докачиваются приложением).

## Сборка
```
csc @build.rsp        # .NET Framework 4.8 (csc из v4.0.30319)
```
Файлы: `src/DictNote.cs` (всё приложение), `src/build.rsp`, `src/app.manifest`,
`tinyasr.dll` (собирается из [tinyasr](https://github.com/dkaraush/tinyasr)
с `--features c-api`, crate-type `cdylib`), `packs.json`, `wer.json`.
Модели (.tzf) скачиваются с https://huggingface.co/TelegramMessenger/TinyASR.

## Лицензия
GNU GPL v3 (см. LICENSE). Движок распознавания —
[tinyasr](https://github.com/dkaraush/tinyasr) © dkaraush / Telegram Messenger
(GPL-3.0+). Модели — [TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR).

Автор идеи и тестирование: Константин Сергеев. Основную часть работы
выполнила модель halogen Qwen 3.8 (агент Hermes, Nous Research).
