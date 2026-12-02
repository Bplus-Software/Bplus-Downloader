ci-test.keystore: PUBLIC TEST-SIGNING KEY for B+ Browser debug builds

- Store password, key password and alias are all: bplus-ci-test
  (they are public on purpose; this key protects nothing).
- It is used by app/build.gradle (signingConfigs.debug) for every debug build,
  so the CI builds published to GitHub all carry the same signature and an
  installed debug build can be updated in place by a newer one.
- It is NOT a release key. Anyone can sign with it. Do not use it for a
  published release of the app. A real release key must be created later and
  stored as a secret in GitHub, never committed.
- Installing a debug build signed with this key over a build signed with a
  different key (for example an older build made by a CI run before this key
  was added) is refused by Android. Uninstall the old version once, then
  install this one. Updates after that install over each other.
