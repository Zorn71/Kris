# Настройка Kris

## 1. Подготовьте ключи и backend

Для ответов ИИ нужен API-ключ сервиса, совместимого с OpenAI Chat Completions. Для озвучивания нужны ключ Fish Audio и ID вашего голоса Fish Audio. Заполните переменные окружения backend:

```text
AI_API_KEY
FISH_AUDIO_API_KEY
FISH_AUDIO_VOICE_ID
```

Не добавляйте значения ключей в GitHub, Android-код, APK или `.env.example`. Локально задайте их в `backend/.env` (этот путь в `.gitignore`); на хостинге сохраните их как encrypted environment secrets. `AI_BASE_URL`, `AI_MODEL` и `PORT` можно настроить при необходимости.

Backend работает на Node.js 20+, не требует npm-пакетов и предоставляет `/healthz`, `/api/chat` и `/api/tts`. Запустите проверки: `node --test backend/test/*.test.js`.

Для публичного развертывания используйте HTTPS. В backend включён базовый лимит частоты запросов на IP; дополнительно настройте авторизацию и ограничения расходов на уровне выбранного хостинга/API gateway.

## 2. Подключите Android-приложение

Установите debug APK и откройте «Настройки». Укажите HTTPS URL backend, например `https://kris.example.com`. Голосовой ввод использует системное распознавание Android с языком `ru-RU`; разрешение на микрофон запрашивается приложением.

## 3. Сборка APK через GitHub Actions

Workflow `.github/workflows/android.yml` собирает `app-debug.apk` на push в `main`, pull request и по ручному запуску. Готовый APK публикуется в артефактах запуска как `kris-debug-apk`.

Для этой сборки GitHub Secrets не нужны: workflow только собирает Android-клиент, а runtime API-ключи нужны backend после развертывания. Не передавайте ключи ИИ/Fish Audio в параметры Gradle или сборки — это встроило бы их в APK. GitHub Secrets имеет смысл использовать в отдельном workflow деплоя, только когда будет выбран конкретный backend-хостинг и способ публикации.
