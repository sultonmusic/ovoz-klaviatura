# Ovoz Klaviatura

Android uchun ovozli klaviatura: mikrofonni bosing, gapiring — so‘zlar matn maydoniga o‘zi yoziladi.
Nutqni aniqlash butunlay telefonda ishlaydi ([tinyasr](https://github.com/dkaraush/tinyasr)), internet kerak emas.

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

Litsenziya: GPL-3.0-or-later (tinyasr va uning modellaridan meros).
