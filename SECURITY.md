# Security

## Reporting a problem

Please do not open a public issue for something that could harm people who use FDP. Use **Security → [Report a vulnerability](https://github.com/OdlarYurdu/FDP/security/advisories/new)** in this repository instead; only its maintainers can read that.

It helps to know the version of FDP and of Android, what happens, and how to make it happen. If a document is needed for it, make one without anything private in it.

## Which versions get corrections

Only the [newest one](https://github.com/OdlarYurdu/FDP/releases/latest). Corrections come out as a new version, which FDP offers by itself.

## What counts

- A document (PDF, Word, PowerPoint, Excel, text, picture) that makes FDP run foreign code, read or send other files, or change what it should not.
- Anything that leaves the phone. FDP connects to GitHub to update itself and to nothing else.
- A way to make FDP install an update that is not from this repository.
- Something that was blacked out and is still in the saved file.
- Another app that gets at documents in FDP.

A document that only fails to open, or closes FDP, is an ordinary error: an [issue](https://github.com/OdlarYurdu/FDP/issues) is the right place for it.

## Is my copy genuine?

Releases since 2.3.0 are signed with the certificate whose SHA-256 is

```
ec14eda41e64b8e11ac769ed09f39e82b91500a44f93345dd926a316882b25cf
```

`apksigner verify --print-certs FDP-….apk` shows it.

## Azərbaycanca

Təhlükəsizlik açığı tapmısınızsa, onu açıq «issue» kimi yazmayın: **Security → [Report a vulnerability](https://github.com/OdlarYurdu/FDP/security/advisories/new)** ilə göndərin, onu yalnız layihənin sahibləri görür. Düzəlişlər həmişə ən yeni versiyada çıxır.
