# FDP

**Android üçün sadə, pulsuz və açıq mənbəli PDF oxuyucu və redaktor.** Quruluşu [Okular](https://okular.kde.org/)-dan, görünüşü Material 3-dən gəlir. Android 12 və yuxarı.

Hesab, reklam və izləmə yoxdur. Sənədləriniz cihazdan çıxmır: internet yalnız GitHub-da yeni versiya olub-olmadığını yoxlamaq və onu yükləmək üçün istifadə olunur (parametrlərdən söndürülür).

*English summary [below](#english).*

## İmkanlar

**Oxumaq**
- Fasiləsiz və ya səhifə-səhifə, tək və qoşa səhifə, üz qabığı rejimi, sağdan sola
- Mündəricat, miniatürlər, qeydlər, əlfəcinlər, qatlar, əlavə fayllar
- Bütün sənəddə axtarış: böyük/kiçik hərf, diakritiksiz, müntəzəm ifadə
- 9 rəng rejimi (gecə, OLED qarası, sepiya, yüksək kontrast və s.), OLED tema, kənarların kəsilməsi
- Səsli oxu, təqdimat rejimi (ekranda çəkməklə), çap
- PDF ilə yanaşı EPUB, XPS, CBZ, FB2 və MOBI (yalnız oxumaq)

**Redaktə (PDF)**
- Çap olunmuş mətni dəyişmək: sətir və ya bütün abzas; şrift, ölçü, rəng, düzləndirmə saxlanılır, abzas yenidən axıdılır
- Vurğulama, altdan və üstdən xətt, qələm, pozan, mətn qutusu, qeyd, ox, fiqurlar, möhürlər
- Səhifələr: yerini dəyişmək, döndərmək, silmək, surətini çıxarmaq, boş səhifə, şəkil və başqa PDF əlavə etmək, ayrı fayla çıxarmaq
- Formalar, əllə çəkilmiş imza, şəkil yerləşdirmək
- Məzmunu həqiqətən silən gizlətmə (redaksiya)
- AES-256 parol, sənəd xüsusiyyətləri, geri al / təkrarla

**Skan və OCR**
- Kamera və ya qalereyadan skan: kağızın kənarı tapılır, düzəldilir, kölgə silinir
- İnternetsiz mətn tanıma: Azərbaycan, ingilis və türk dilləri

## Məhdudiyyətlər

- Rəqəmsal imzada FDP yalnız sənədin sonradan dəyişib-dəyişmədiyini göstərir; sertifikatı yoxlamır və sertifikatla imzalamır.
- Skan olunmuş (şəkil) səhifədəki hərflər birbaşa dəyişdirilmir; OCR onları axtarılan edir.
- Sağdan sola yazılan (ərəb, ibrani) çap mətninin redaktəsi dəstəklənmir.

## Yığmaq

Android SDK (platforma 37.1) və JDK 17+ lazımdır.

```bash
./gradlew :app:assembleRelease
```

APK-lar `app/build/outputs/apk/release/` qovluğundadır: hər prosessor növü üçün ayrıca və bir ümumi (`universal`).

İmza açarı dəyişənlərlə verilir. Verilməsə, APK sınaq açarı ilə imzalanır (yaymaq üçün deyil):

| Dəyişən | Mənası |
|---|---|
| `FDP_KEYSTORE_FILE` | keystore faylının yolu |
| `FDP_KEYSTORE_PASSWORD` | keystore parolu |
| `FDP_KEY_ALIAS` | açarın adı |
| `FDP_KEY_PASSWORD` | açarın parolu |

### Yeni versiya buraxmaq

Tətbiq açılanda GitHub-dakı son relizə baxır və yenisi varsa, istifadəçidən soruşub quraşdırır. Bunun üçün:

1. `app/build.gradle.kts` faylında `versionCode` və `versionName` artırılır, yeniliklər `.github/release-notes.md` faylına yazılır (tətbiqdəki pəncərədə göstərilir).
2. Dəyişiklik `main`-də olanda GitHub-da **Actions → Release → Run workflow** basılır. APK-lar yığılır, imzalanır və relizlə birlikdə dərc olunur.

İmza açarı `FDP_SIGNING_KEY` adlı Actions sirrindədir (keystore faylının base64 mətni). Açar heç vaxt dəyişməməlidir, əks halda Android yeniləməni qəbul etmir.

Testlər:

```bash
./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest
```

## Kodun quruluşu

| Paket | Nədir |
|---|---|
| `engine` | MuPDF üzərində PDF işi: mətn redaktəsi, qeydlər, formalar, səhifələr, saxlama. Android ekranından asılı deyil |
| `reader` | Açıq sənədin vəziyyəti, səhifə düzülüşü, çəkim, OCR, səsli oxu, şəkil emalı |
| `data` | Ayarlar, son fayllar, faylların oxunub-yazılması |
| `ui` | Jetpack Compose ekranları |

MuPDF sənədi eyni anda bir axından istifadə oluna bilər, ona görə bütün mühərrik işi `reader/Engine.kt`-dəki tək axında gedir.

## Lisenziya

[AGPL-3.0](LICENSE), çünki [MuPDF](https://mupdf.com/) bu lisenziya ilədir. İstifadə olunan digər işlər: [NOTICES.txt](app/src/main/assets/NOTICES.txt).

## English

FDP ("PDF" backwards) is a free PDF reader and editor for Android 12+, laid out like KDE's Okular with a Material 3 look, in English and Azerbaijani. It edits printed text with paragraph reflow, annotates, manages pages, fills forms, places drawn signatures, redacts for real, scans paper and recognizes text offline (Azerbaijani, English, Turkish). Documents never leave the device; the internet is used only to look for new versions on GitHub and to download them, which can be switched off.

It does not sign with certificates or verify who signed a document. Build it with `./gradlew :app:assembleRelease`; the table above lists the signing variables. Licensed under AGPL-3.0.
