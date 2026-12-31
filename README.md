# FDP

**Android üçün sadə, pulsuz və açıq mənbəli PDF, Word və PowerPoint oxuyucusu və redaktoru, Excel cədvəllərinin oxuyucusu.** Quruluşu [Okular](https://okular.kde.org/)-dan, görünüşü Material 3-dən gəlir. Android 12 və yuxarı.

Hesab, reklam və izləmə yoxdur. Sənədləriniz cihazdan çıxmır: internet yalnız GitHub-da yeni versiya olub-olmadığını yoxlamaq və onu yükləmək üçün istifadə olunur. Avtomatik yoxlama parametrlərdən söndürülür, onda yalnız “Yeni versiyanı indi yoxla” basılanda yoxlanılır. Tətbiq GitHub-dan başqa heç bir ünvana etibar etmir (`res/xml/network.xml`), Word redaktorunun isə şəbəkəyə çıxışı ümumiyyətlə yoxdur.

*English summary [below](#english).*

![OLED rejimində PDF, səhifənin üstündə mətn redaktəsi, Word redaktoru, slaydlar və skan](.github/screens.webp)

## İmkanlar

| | Oxumaq | Redaktə | Saxlamaq |
|---|---|---|---|
| **PDF** | bəli | çap mətni, qeydlər, səhifələr, formalar, düsturlar | PDF, Word, mətn |
| **Word** (DOCX, DOC) | bəli | Word kimi, tam | DOCX, PDF |
| **PowerPoint** (PPTX, PPSX) | bəli | slaydların mətni | PPTX, Word, PDF |
| **Köhnə PowerPoint** (PPT, PPS) | bəli | slaydların mətni, yeni PPTX-də | PPTX, Word, PDF |
| **Excel** (XLSX, XLSM, XLS) və **CSV, TSV** | bəli | səhifələrində qeydlər | PDF, Word |

**Oxumaq**
- Fasiləsiz sürüşdürmə və ya kitab kimi vərəqləmə, tək və qoşa səhifə, üz qabığı rejimi, sağdan sola
- Eyni anda 5-ə qədər sənəd: yuxarıdakı + ilə açılır, adına toxunub birindən o birinə keçilir; hər biri öz səhifəsini və saxlanmamış dəyişikliklərini saxlayır
- Mündəricat, miniatürlər, qeydlər, əlfəcinlər, qatlar, əlavə fayllar
- Bütün sənəddə axtarış: “Hər yerdə” (sözün içində də) və ya “Tək söz”; istəyə görə böyük/kiçik hərf və diakritiksiz
- Vurğulanan yerlərin və qeydlərin bir siyahısı; Word və ya mətn faylı kimi çıxarılır
- 4 rəng rejimi: adi, mavi işığı kəsən göz qoruma, OLED (tam qara kağız, ağ hərflər, şəkillər öz rəngində) və kontrast; tətbiqin özü üçün açıq, tünd və OLED mövzu; kənarların kəsilməsi
- Səsli oxu (oxunan cümlə və söz səhifədə işarələnir), təqdimat rejimi (ekranda çəkməklə), çap
- PDF ilə yanaşı EPUB, XPS, CBZ, FB2 və MOBI (yalnız oxumaq)
- Mətn (TXT), Markdown və veb səhifə (HTML) səhifə-səhifə oxunur: axtarış, səsli oxu, qeydlər, birləşdirmə, Word-ə çevirmə işləyir. Faylın özü dəyişmir, qeydlər və redaktə PDF kimi saxlanılır

**Cədvəllər (XLSX, XLS, CSV, TSV)**
- Səhifə yox, əsl cədvəl kimi açılır: yerində qalan başlıqlar, iki barmaqla böyütmə, vərəqlər aşağıda, birləşmiş xanalar, sərhədlər, rənglər, şərti rənglər və zolaqlar, rəqəm və tarixlər Excel-dəki kimi
- Xanaya toxunanda tam qiyməti, düsturu, qeydi və keçidi görünür; basılı tutub çəkəndə bir neçə xana seçilir və cəmi, ortası, ən kiçiyi, ən böyüyü deyilir; seçilən yer Excel-ə yapışdırmaq üçün kopyalanır
- Diaqramlar, şəkillər və fiqurlar öz yerində, Excel-dəki kimi: sütun, xətt, sahə, dairə, halqa, nöqtə, radar, səth, birja, şəlalə, histoqram, ağac xəritəsi və başqaları. Toxunanda diaqram bütün ekranda açılır və barmaq altındakı dəyəri göstərir; şəkil böyüdülür
- Xanaların görünüşü tam: xananın içində müxtəlif rəngli və ölçülü sözlər, maili və şaquli yazı, ikon dəstləri, zolaqlar, mini-qrafiklər, ikiqat və çarpaz sərhədlər
- Köhnə Excel faylları (.xls, Excel 5–2003) çevrilmədən, birbaşa oxunur; makrolar heç vaxt işləmir. Bəzi bankların .xls adı ilə verdiyi veb və mətn cədvəlləri də açılır
- Bütün vərəqlərdə axtarış, xanaya keçmək, sütunun enini dəyişmək; tünd mövzuda cədvəl də tünd olur
- Bir toxunuşla səhifələrə çevrilir: qeydlər, çap, PDF və Word kimi saxlamaq, başqa sənədlərlə birləşdirmək

**Word (DOCX, DOC)**
- DOCX fayllar PDF kimi, səhifə-səhifə oxunur
- Köhnə Word faylları (DOC, Word 97–2003) da açılır; redaktə edəndə yeni DOCX yaranır, köhnə fayl dəyişmir
- Word kimi redaktə: stillər, şrift ölçüsü, rəng, düzləndirmə, siyahılar, cədvəllər, şəkillər, keçidlər, tap və əvəz et; DOCX və ya PDF kimi saxlamaq
- DOCX-in özü redaktə olunur, PDF-dən yenidən düzəldilmir: kolontitullar, şəkillər və stillər yerində qalır
- PDF → Word: abzaslar, başlıqlar, siyahılar, cədvəllər, sütunlar, kolontitullar və şəkillər; PDF-in özü dəyişmir

**PowerPoint (PPTX)**
- PPTX və PPSX fayllar PDF kimi oxunur: hər slayd bir səhifə, öz şriftləri, mövzusu, cədvəlləri, diaqramları və SmartArt-ı ilə; mətn axtarılır, seçilir, səslə oxunur
- Slaydların mətnini dəyişmək: mətnə toxunub yazırsınız, slayd dərhal yenilənir. Fayl PPTX kimi saxlanılır; yalnız dəyişən slaydların mətni təzədən yazılır, şəkil, dizayn və animasiyalar olduğu kimi qalır
- Təqdimat rejimi: slaydlar bütün ekranda, keçidləri, animasiyaları və hərəkətli şəkilləri (GIF) ilə; toxunanda növbəti addım gəlir
- PowerPoint 97–2003 faylları (.ppt, .pps) telefonda PPTX-ə çevrilir və eyni cür oxunur. Köhnə fayl dəyişmir: redaktə yeni PPTX yaradır
- PPTX → Word: hər slayd bir səhifə olur, fonu arxada, mətni üstdə və redaktə edilən
- Slaydlara qeyd və imza qoymaq, çap etmək, PDF kimi saxlamaq olur

**Düsturlar**
- LibreOffice Math-dakı elementlərlə düstur redaktoru: inteqral, cəm, limit, kəsr, matris, yunan hərfləri və s. (370-dən çox element); PDF-də kəskin çizgi kimi, Word-də əsl Word düsturu kimi saxlanılır və sonra dəyişdirilə bilir
- PDF mətnini dəyişəndə riyazi işarələr paneli (𝑥, ≤, ∈ …) və mətnin içində düstur: limitli inteqral, cəm, kəsr, kök

**Redaktə (PDF)**
- Çap olunmuş mətni dəyişmək: sətir və ya bütün abzas; yazdıqca səhifədə canlı görünür; şrift, ölçü, rəng, düzləndirmə saxlanılır, abzas yenidən axıdılır, altındakı mətn, cədvəl və şəkillər aşağı sürüşüb yer açır
- Tap və əvəz et: bir-bir və ya hamısı birdən
- Vurğulama, altdan və üstdən xətt, qələm, pozan (bütöv xətt və ya yalnız bir hissəsi), mətn qutusu, qeyd, ox, fiqurlar, möhürlər
- Səhifələr: yerini dəyişmək, döndərmək, silmək, surətini çıxarmaq, boş səhifə, şəkil və başqa PDF əlavə etmək, ayrı fayla çıxarmaq
- Birləşdirmək (PDF, Word, PowerPoint və şəkillər bir PDF-də), səhifələrə və ya fəsillərə görə bölmək, faylı kiçiltmək
- Formalar, əllə çəkilmiş imza, şəkil yerləşdirmək; onları istənilən səhifəyə sürüşdürmək
- Məzmunu həqiqətən silən gizlətmə (redaksiya): qaranın altındakı mətn, şəkil, forma və əl yazısı fayldan çıxır, mündəricatdakı, sənədin başlığındakı, açar sözlərindəki və ekran oxuyucuları üçün saxlanan surətləri də
- AES-256 parol, sənəd xüsusiyyətləri, geri al / təkrarla

**Skan və mətn tanıma** (hamısı telefonun özündə, internetsiz)
- FDP-nin öz kamerası: kağızın kənarı canlı görünür, səhifə tərpənməyəndə şəkil özü çəkilir, səhifələr dalbadal gəlir; çəkiliş səslə, titrəyişlə və ekranda bilinir
- Əyilmiş səhifə düzləndirilir, kölgə silinir, tərs səhifə çevrilir; şəkil qaranlıq, bulanıq və ya yarımçıqdırsa, kiçik animasiya necə çəkməyi göstərir (söndürmək olur)
- 4 görünüş: rəngli sənəd, “Word kimi” (tam ağ kağız, qara hərflər), boz, orijinal
- Hər səhifənin mətni özü tanınır: Azərbaycan, türk, ingilis və latın əlifbalı digər dillər, yunan hərfləri. Alınan PDF-də axtarmaq və kopyalamaq olur

**Şəkillərdən PDF**
- Yüzlərlə şəkil bir PDF-də: sıranı dəyişmək, ada və ya tarixə görə düzmək, döndərmək, səhifə ölçüsü, keyfiyyət və gözlənilən fayl ölçüsü
- “Orijinal” keyfiyyətdə JPEG şəkillər olduğu kimi yazılır; çəkiliş yeri kimi gizli məlumat PDF-ə düşmür

## Məhdudiyyətlər

- PDF → Word mətnin rahat redaktəsi üçündür: sətir və səhifə sonları bir qədər sürüşə, mürəkkəb səhifə quruluşu sadələşə bilər. Diaqram və düsturlar şəkil kimi keçir. Skan olunmuş sənəddə əvvəlcə mətn tanınmalıdır.
- Səhifə kimi oxuyanda animasiya görünmür, onlar təqdimat rejimindədir; video oynadılmır (ilk şəkli görünür), amma faylda qalır. Redaktədə yalnız mətn dəyişir: yeni slayd və şəkil əlavə olunmur, diaqram və SmartArt-ın yazısı dəyişmir; telefonda olmayan şriftin yerinə eninə ən yaxın pulsuz şrift işlədilir. TIFF şəkilləri görünmür, WordArt-ın qövsdən başqa formaları düz mətn kimi yazılır. Köhnə .ppt-də animasiya qalmır, diaqram şəkil kimi görünür. Word və PowerPoint 97-dən əvvəlki, həmçinin parollu .doc və .ppt açılmır.
- Veb səhifə internetsiz və skriptsiz açılır: yalnız faylın öz içindəki şəkillər görünür. 8 MB-dan böyük mətn faylı açılmır.
- Cədvəllər yalnız oxunur: xanalar dəyişdirilmir. Düsturların nəticəsi faylda saxlanılandır. Xəritə diaqramı sütunlarla göstərilir; göstərilə bilməyən rəsm varsa, bu barədə yazılır. Milyondan artıq dolu xananın qalanı göstərilmir; səhifəyə çevirəndə bir vərəqdən ən çoxu 20 000 sətir və 256 sütun düşür. Parollu fayllar və Excel 5-dən əvvəlki .xls açılmır.
- Word və slayd redaktorları, eləcə də içində əyri və ya sağdan sola yazı kimi qeyri-adi şeylər olan sənədlər Android System WebView ilə işləyir; o çox köhnədirsə, Play Store-dan yenilənməlidir.
- Rəqəmsal imzada FDP yalnız sənədin sonradan dəyişib-dəyişmədiyini göstərir; sertifikatı yoxlamır və sertifikatla imzalamır.
- Skan olunmuş (şəkil) səhifədəki hərflər birbaşa dəyişdirilmir; tanınan mətn onları axtarılan edir. Əlyazma, ərəb və kiril yazısı tanınmır.
- Sağdan sola yazılan (ərəb, ibrani) çap mətninin redaktəsi dəstəklənmir.

## Təhlükəsizlik

- Şəbəkə: yalnız GitHub-un dörd ünvanı, yalnız HTTPS. Yeniləməni Android ancaq eyni açarla imzalanıbsa qəbul edir.
- Cəmi üç icazə var: internet və quraşdırma (yalnız yeniləmə üçün) və kamera. Kamera yalnız skan ekranında işləyir; şəkillər və tanınan mətn telefondan çıxmır.
- Başqa proqram FDP-yə öz sənədini verə bilər, amma FDP-nin şəxsi fayllarını açdıra bilməz.
- Sənəddəki keçid yalnız veb, e-poçt və telefon ünvanına aparır, həmişə əvvəlcə soruşulur. PDF-dəki skriptlər işə salınmır.
- Word sənədi və təqdimat şəbəkəsiz, faylsız, ayrıca prosesdə göstərilir; yaddaşı doldurmaq üçün düzəldilmiş fayllar rədd edilir.
- Skanın modellərini işlədən kitabxana (ONNX Runtime) FDP üçün açıq mənbə kodundan yığılır: içində yalnız skana lazım olan hissələr var, statistika və şəbəkə kodu yoxdur. Hər APK-da məhz bu kitabxananın olduğu yoxlanılır.
- Səsli oxu yalnız telefonun özündə işləyən səslərdən istifadə edir.
- Parollu sənədin şəkli son fayllar siyahısında göstərilmir; sənədlər və imza bulud ehtiyat nüsxəsinə düşmür.
- Açıq tapmısınızsa, onu gizli bildirin: [SECURITY.md](SECURITY.md). Yayımlanan APK-nın imzasını necə yoxlamaq da oradadır.
- Hər APK imzalanmazdan əvvəl yoxlanılır: adı, versiyası və yalnız bu icazələrin olması (`.github/inspect.sh`).
- Yığma: GitHub Actions addımları, Gradle və bütün kitabxanalar yoxlama cəmi ilə bərkidilib (`gradle/verification-metadata.xml`). Kitabxana yenilənəndə cəmlər də boş keşlə yenilənir, yoxsa siyahı natamam qalır: `GRADLE_USER_HOME=$(mktemp -d) ./gradlew --write-verification-metadata sha256 :app:assembleRelease :app:lintDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest`.

## Yığmaq

Android SDK (platforma 37.2) və JDK 17+ lazımdır.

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
2. Dəyişiklik `main`-də olanda GitHub-da **Actions → Release → Run workflow** basılır. APK-lar yığılır, ayrıca maşında imzalanır (yığan maşın açarı görmür) və relizlə birlikdə dərc olunur.

İmza açarı `release` mühitinin (Settings → Environments) `FDP_SIGNING_KEY` adlı sirrindədir (keystore faylının base64 mətni); onu yalnız release axınının son işi, `main`-dən görür. İçində iki açar var: köhnə (`androiddebugkey`) və yeni (`fdp`). `.github/sign.sh` yeni açarla imzalayır və köhnə açarın təsdiqini (`.github/signing-lineage`, gizli deyil) əlavə edir; Android yeniləməni buna görə qəbul edir. Bu fayl itməməlidir: onsuz yeniləmə buraxmaq mümkün deyil.

Testlər:

```bash
./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest
```

## Kodun quruluşu

| Paket | Nədir |
|---|---|
| `engine` | MuPDF üzərində PDF işi: mətn redaktəsi, qeydlər, formalar, səhifələr, saxlama. Android ekranından asılı deyil |
| `engine/word` | PDF səhifəsindən Word sənədi: abzas, cədvəl və sütunların tapılması, DOCX yazılması. Saf Kotlin |
| `office` | DOCX və PPTX-in redaktorsuz, birbaşa səhifələrə düzülməsi və PDF kimi yazılması |
| `word` | Word və slayd redaktorlarının ekrana, Word sənədinin və təqdimatın PDF-ə bağlanması |
| `web` | Şəbəkədən ayrılmış veb səhifə (Word və düstur redaktoru bunun üzərindədir) |
| `reader` | Açıq sənədin vəziyyəti, səhifə düzülüşü, çəkim, səsli oxu, skan olunan səhifələr |
| `scan` | Skanın modelləri: künclər, düzləndirmə, təmizləmə, mətn. Android-dən asılı deyil; modellərin mənbəyi [scan/README.md](scan/README.md)-də, onları işlədən kiçik kitabxana isə [scan/engine](scan/engine/README.md)-dədir |
| `data` | Ayarlar, son fayllar, faylların oxunub-yazılması |
| `ui` | Jetpack Compose ekranları |

Word və düstur redaktorlarının və slaydların veb hissəsi (`word/` qovluğu; [SuperDoc](https://github.com/superdoc-dev/superdoc), [MathLive](https://github.com/arnog/mathlive), [MathJax](https://github.com/mathjax/MathJax), [pptx-renderer](https://github.com/aiden0z/pptx-renderer)) hazır şəkildə `assets/word`, `assets/formula` və `assets/slides`-dadır. Dəyişəndə yenidən yığılır:

```bash
cd word && npm ci && node build.mjs
```

MuPDF sənədi eyni anda bir axından istifadə oluna bilər, ona görə bütün mühərrik işi `reader/Engine.kt`-dəki tək axında gedir.

## Lisenziya

[AGPL-3.0](LICENSE), çünki [MuPDF](https://mupdf.com/) və SuperDoc bu lisenziya ilədir. İstifadə olunan digər işlər: [NOTICES.txt](app/src/main/assets/NOTICES.txt).

## English

FDP ("PDF" backwards) is a free reader and editor of PDF, Word and PowerPoint documents, and a reader of Excel tables, for Android 12+, laid out like KDE's Okular with a Material 3 look, in English and Azerbaijani.

- **PDF**: edits printed text live on the page and moves what stands below out of the way; find and replace; annotations with a list of all highlights and notes that can be saved as Word or text; formulas (integrals, sums, matrices and the other elements of LibreOffice Math); pages, forms, drawn signatures, real redaction; merging, splitting and shrinking. What is blacked out leaves the file, with its hidden copies.
- **Several documents at once**: up to five, each with its own page and unsaved changes.
- **Word (DOCX, and DOC of Word 97 to 2003)**: opens like a PDF and is edited like in Word. An old DOC is never written over: editing makes a new DOCX. A PDF can be turned into a Word document with real paragraphs, lists and tables.
- **PowerPoint (PPTX)**: read like a PDF, one slide per page. The text of slides can be changed and saved as PowerPoint, with pictures, design and animations untouched, and a presentation can become a Word document. Presentation mode plays transitions, animations and GIFs. Presentations of PowerPoint 97 to 2003 (.ppt) are read, too; changing their text makes a new PPTX.
- **Excel (XLSX, and XLS of Excel 5 to 2003) and tables as text (CSV, TSV)**: a real table, not pages: headings that stay in place, pinch to zoom, joined cells, conditional colours, numbers and dates as Excel shows them. Touch a cell for its value and formula, hold and draw for sums and averages, search all sheets. One tap turns it into pages for notes, printing and PDF. Charts, pictures and shapes stand where Excel puts them; touch a chart and it fills the screen and tells the value under your finger. Tables are only read: cells cannot be changed. Macros never run, and a map is shown as bars.
- **Text, Markdown and web pages**: laid out on pages and read like a PDF. A web page gets neither scripts nor the network. The file itself is never changed.
- **Scanner**: its own camera with live edges, photos taken by themselves, bent pages made flat, black letters on white paper, hints when a photo is bad, and offline text recognition in languages with Latin letters. Hundreds of pictures become one PDF.
- **Reading at night**: black paper with pictures in their own colours.

Documents never leave the device; the internet is used only to look for new versions on GitHub and to download them. The automatic check can be switched off; then it looks only when you ask. No other address is trusted, and the editors have no network access at all. The camera is used only on the scan screen, and the library behind the scanner is built from its sources without the parts for statistics and the network.

It does not sign with certificates or verify who signed a document. Build it with `./gradlew :app:assembleRelease`; the table above lists the signing variables. Licensed under AGPL-3.0.
