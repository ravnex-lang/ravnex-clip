# RAVNEX Clip V5.0.0 — TEST APK Artifact Manifest

- **Artifact Branch:** `artifacts/v5-antigravity`
- **Source Branch:** `feature/ravnex-clip-v5-antigravity`
- **Source Commit SHA:** `335b01b7f4f4ee3f75d5731cd3ac9f278d58cd50`
- **Package ID:** `com.ravnex.clip`
- **Version:** `5.0.0` (`versionCode = 55`)
- **APK File Name:** `RAVNEX-Clip-V5-TEST.apk`
- **APK Exact Size:** `215814864` bytes (`205.82 MiB`)
- **APK Full SHA-256:** `d65f0e8ed5796d6391447a8a5eef78ac97972d7f689bd2082996735946400a7d`
- **Signing Certificate SHA-256 (TEST Signer — V4.5.2–V4.9.2 upgrade compatible):** `d8bb97d34facaacdc37173fe77c135da2ee86111009ee9f8b42b5c7ed060e876`
- **Split Parts:** `6` parts (`<= 40 MiB` each)
- **Verification Summary:** `201/201` JVM unit tests PASS (`186` baseline + `15` V5 tests), Live PostgreSQL 16.15 RLS & Rollback `9/9` PASS, Host FFmpeg 9:16 1080×1920@60fps PASS, `assembleDebug`, `assembleRelease`, `lintVitalRelease`, 3-ABI `libravnex_whisper.so`, `16/16` DEX symbols PASS. Physical POCO X8 Pro & live Supabase cloud project: `NOT_TESTED / NOT_PROVISIONED`.

## Termux Tek Komutla İndirme, Birleştirme ve Doğrulama (`/sdcard/Yeni klasör`)

```bash
mkdir -p "/sdcard/Yeni klasör/ravnex-v5" && cd "/sdcard/Yeni klasör/ravnex-v5" && rm -rf repo_v5 && git clone --depth 1 --single-branch --branch artifacts/v5-antigravity https://github.com/ravnex-lang/ravnex-clip.git repo_v5 && cd repo_v5 && cat RAVNEX-Clip-V5-TEST.apk.part* > "../RAVNEX-Clip-V5-TEST.apk" && cp SHA256SUMS.txt .. && cd .. && sha256sum -c <(grep "RAVNEX-Clip-V5-TEST.apk$" SHA256SUMS.txt) && ls -lh "RAVNEX-Clip-V5-TEST.apk"
```

## Checksums (`SHA256SUMS.txt`)

```text
3e09b7a0e0fa5f5b5a42829ddb4625930dcf524d636c16a201cad298fc413965  RAVNEX-Clip-V5-TEST.apk.part001
e668502dd332171b5d496da62326347e234fad70045a40de62b7856dc366599a  RAVNEX-Clip-V5-TEST.apk.part002
032b1d6b27d60def2fad11a973a3176b40fe2aff31d9d612a1c6af22fd895883  RAVNEX-Clip-V5-TEST.apk.part003
905d74baf1032479eb394b611bffac25bff8968412479abfcc1fecfb05c8556e  RAVNEX-Clip-V5-TEST.apk.part004
1fa11d191e32c3b2403c660a40f2e192230647efa2379f4da1c011d631f5bbf1  RAVNEX-Clip-V5-TEST.apk.part005
82bb82427ea8590b5b8b679edc94b3e6c9cb6fe8ea7d84448766d2783fd111a1  RAVNEX-Clip-V5-TEST.apk.part006
d65f0e8ed5796d6391447a8a5eef78ac97972d7f689bd2082996735946400a7d  RAVNEX-Clip-V5-TEST.apk
```
