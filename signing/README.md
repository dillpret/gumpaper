# Signing

- `preview.keystore` signs **preview** builds (app id `app.gumpaper.preview`). It is deliberately
  public: preview builds are a separate app with their own throwaway data, so the key protects
  nothing. Committing it keeps it stable, so each preview installs over the last one.
  Store and key password: `gumpaper-preview`, alias `preview`.
- The **release** key (app id `app.gumpaper`, the everyday app) is never committed. CI reads it from
  the repository secrets `GUMPAPER_RELEASE_KEYSTORE_B64` (base64 of the PKCS12 file) and
  `GUMPAPER_RELEASE_PASSWORD` (store and key password, alias `gumpaper`). Its certificate's SHA-256
  is pinned in `release-cert-sha256.txt`; CI refuses to publish a release APK signed with anything
  else, because a different key forces an uninstall, which deletes every note (SCOPE-02, ENG-07).
- The owner keeps an off-device backup of the release keystore and password (ENG-07, ADR 0011).
