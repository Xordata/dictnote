# Сборка Android-версии DictNote (мост tinyasr + Java-приложение)

Полностью локальный блокнот-диктофон: движок [tinyasr](https://github.com/dkaraush/tinyasr)
(INT4 Zapformer, 75 языков) работает на телефоне без интернета. GPL-3.0.

## Как собрать (Windows или Linux)

Инструменты (пути по умолчанию — `U:/AISess/tools/android`, правятся в `build.sh`):
- Rust + `rustup target add aarch64-linux-android`
- Android SDK: platform android-35, build-tools 35.0.0, NDK r29
- JDK 17+ (javac/keytool), Python 3

```
bash mkkeystore.sh   # разово: release-кит (пароль в keystore.pass — не коммитить!)
bash build.sh        # rust -> javac -> d8 -> aapt2 -> zipalign -> apksigner
# результат: DictNote-1.0-android.apk
```

## Структура

- `jni/` — Rust cdylib-мост (`dictnote_jni`), нулевые C-зависимости: tinyasr (path-dep) + jni + libc.
  Big-core pinning по EAS-capacity (рецепт из tinyasr.h) — `nativePinBigCores`.
- `app/src/world/xor/dictnote/` — Java без AndroidX: `MainActivity` (UI строится кодом),
  `Dictation` (AudioRecord 16k → session events), `ModelManager` (assets → files, докачка
  языков: зеркало из настройки → HuggingFace .gz), `Native` (JNI).
- `assets/models/` — en-ru-uk.tzf + silero_vad.onnx + tinylid.bin + tinypar.tpar + packs.json
  (~44 МБ, APK ≈ 40 МБ). Остальные ~75 языков докачиваются при выборе.
- Протокол событий движка (commit/partial/replace/eou) — как в Windows-версии (DictNote.cs).

## Отличия от Windows-версии (v1.1)

- Таймкоды — галочка в настройках (м:сс к абзацам, формат как в Windows).
- Диктовка — в foreground-сервисе (тип microphone): сворачивание/экран выключен не прерывают.
- Расшифровка файлов — через MediaCodec (mp3/m4a/ogg/flac/wav), живые строки с таймкодами.
- Нет выбора микрофона (всегда основной).
