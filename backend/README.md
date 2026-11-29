# TAK1 AI Backend Proxy

این سرور واسط امن برای اتصال اپلیکیشن اندروید به مدل‌های زبانی (Groq، OpenRouter، Ollama، OpenAI و در صورت انتخاب Gemini) است.

## ویژگی‌های امنیتی
- هیچ کلید API (مانند `GROQ_API_KEY`، `OPENROUTER_API_KEY`، `OPENAI_API_KEY`، `GEMINI_API_KEY`) در APK یا DataStore اندروید قرار نمی‌گیرد و فقط در متغیرهای محیطی سرور خوانده می‌شود.
- احراز هویت کلاینت با `Authorization: Bearer <token>` و مقایسه امن زمانی (`crypto.timingSafeEqual`).
- محدودسازی نرخ درخواست (`RATE_LIMIT_MAX_REQUESTS` در بازه `RATE_LIMIT_WINDOW_MS`) با پاسخ `HTTP 429` و هدر `Retry-After`.
- حذف خودکار هرگونه توکن یا کلید از لاگ‌ها و پیام‌های خطا.

## اجرای محلی یا روی سرور
```bash
cd backend
cp .env.example .env
# مقادیر CLIENT_AUTH_TOKENS و کلید سرویس مورد نظر را در محیط سرور تنظیم کنید
npm start
```
