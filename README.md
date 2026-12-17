# Ovoz Klaviatura

Android uchun ovozli klaviatura: mikrofonni bosing, gapiring — so‘zlar matn maydoniga o‘zi yoziladi.
Nutqni aniqlash butunlay telefonda ishlaydi ([tinyasr](https://github.com/dkaraush/tinyasr)), internet kerak emas.

**So‘z takliflari:** yozayotgan so‘zingiz to‘ldiriladi va keyingi so‘z taklif qilinadi; klaviatura siz ishlatgan so‘zlarni o‘rganib boradi.

**Funksiyalar (⊞):** bufer tarixi, skrinshotni bir bosishda qo‘yish, emoji, ovozli tarjima (gapirasiz — EN/RU/UZ/TJ ga tarjima qilinib yoziladi), yozilgan matnni tarjima qilish. Tarjima internet orqali (Google Translate).

**Tillar:** O‘zbek (lotin), Ўзбек (кирилл), Тоҷикӣ, Русский, English — ham ovoz, ham oddiy yozish tugmalari.

## APK olish
GitHub Actions har `main`ga yuklashda APK yasaydi va uni **Releases** sahifasiga qo‘yadi
(`OvozKlaviatura.apk`, Android 8+, arm64, ~115 MB — 3 ta ovoz modeli ichida).

## O‘rnatish
1. APK ni o‘rnating va ilovani oching.
2. Mikrofonga ruxsat bering → «Klaviaturani yoqish» → «Klaviaturani tanlash».
3. Istalgan ilovada 🎤 tugmasini bosib gapiring. ⌨ — yozish rejimi, 🌐 — boshqa klaviatura.

## O‘zingiz yig‘ish
```bash
rustup target add aarch64-linux-android
scripts/build-engine.sh          # dvigatel + modellar
gradle assembleRelease           # Android SDK 34, NDK 27, CMake 3.22.1
```

Lug‘atlar: [uzb-frequent-words](https://github.com/kaharjan/uzb-frequent-words) (GPL-3.0), [Uzbek-Corpus-Sample](https://github.com/elmurod1202/Uzbek-Corpus-Sample) (CC BY 4.0), [uniparser-grammar-tajik](https://github.com/timarkh/uniparser-grammar-tajik) (MIT), [FrequencyWords](https://github.com/hermitdave/FrequencyWords) (CC BY-SA 4.0) — `scripts/build-dicts.py`.

Litsenziya: GPL-3.0-or-later (tinyasr va uning modellaridan meros).
