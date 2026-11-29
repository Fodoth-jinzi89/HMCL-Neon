# Fork-Owned Build Signing

## Goal

Make builds produced by this fork pass `IntegrityChecker.isSelfVerified()` and carry verifiable
build provenance, so `isOfficial()` returns `true` and the launcher stops describing its own
releases as unofficial.

This record covers the trust-root change, the release pipeline, and the CurseForge degradation
that shipped alongside it. It does not change plugin trust, plugin signatures, or the updater.

## Why This Was Needed

`IntegrityChecker.isOfficial()` is:

```java
return isSelfVerified() || (Metadata.GITHUB_SHA != null && Metadata.BUILD_CHANNEL.equals("nightly"));
```

`isSelfVerified()` reads `META-INF/hmcl_signature` from the running archive and verifies it with
`assets/hmcl_signature_publickey.der`. The published `yuanli-1` and `yuanli-2` artifacts were built
locally, so they had neither a signature nor `hmcl.version.hash`. Both inputs to that expression
were therefore false.

That single boolean drives three user-visible behaviors:

- `MicrosoftAccountLoginPane` and `CreateAccountPane` render the "unofficial build" warning.
- `UpdateHandler` refuses to apply an update when the running JAR is not verified.
- The scanner reports in issue #7384 flagged the same unsigned, unattested binary (8/60 on
  VirusTotal, versus 4/67 for the official artifact). Both files carry identical tags
  (`peexe`, `overlay`, `detect-debug-environment`, `obfuscated`); the delta is heuristic engines
  reacting to a binary with no reputation.

Code signing and JAR signing are separate problems. Authenticode on the executable is not
addressed here.

## Trust Root Rotation

Upstream's private key is not available, so `isSelfVerified()` could never succeed with the
committed upstream public key. The trust root is therefore replaced with a key this fork owns:

- `HMCL/src/main/resources/assets/hmcl_signature_publickey.der` is a 4096-bit RSA X.509 public key.
- The PKCS#8 private key exists only as the `HMCL_SIGNATURE_KEY_BASE64` repository secret.
  It is never committed and never printed.

### Compatibility Cost

This fork no longer accepts upstream-signed binaries, and upstream will not accept ours. That is
acceptable because the updater is disabled in this fork: `Metadata.HMCL_UPDATE_URL` is blank, and
`UpdateChecker.init()` returns before it calls `requestCheckUpdate`. The signature check in
`UpdateHandler.requestUpdate` never runs. Nothing in this build consumes an upstream-signed update.

If the updater is ever re-enabled, the signature check in `UpdateHandler.requestUpdate` becomes
live and this trade-off must be revisited.

## Signing Is Charset-Sensitive

`attachSignature` in `HMCL/build.gradle.kts` digests each entry name before hashing its contents.
It previously used `name.toByteArray()`, the platform default charset, while
`IntegrityChecker.verifyJar` always digests with UTF-8. The two agree only while every entry name
is ASCII, which is true today and is not a property worth relying on. The build now states UTF-8
explicitly.

## Release Pipeline

`release.yml` was written for the upstream repository and could not produce a release here:

- A job guard of `github.repository == 'HMCL-Community/HMCL-CE'` skipped the job entirely.
- The version regex accepted `-release.N`, `-beta.N` and `-preview.N`, but this fork's tags are
  `-yuanli-N`. Note the separator differs: a dot upstream, a hyphen here.
- The ModelScope mirror dispatches to upstream's dataset and would have failed a release that had
  already been published.

All three are addressed; the mirror step now reports a notice and exits successfully outside the
upstream repository. `release.yml` also requires `HMCL_SIGNATURE_KEY_BASE64` and fails fast when
it is absent, which is intentional: publishing an unsigned release silently is worse than failing.

## CurseForge Degradation

`CurseForgeRemoteAddonRepository.API_KEY` is injected at build time from `CURSEFORGE_API_KEY`.
It is not a user-facing setting and cannot be supplied at runtime. Without it:

- `isAvailable()` is false, so the download page drops the CurseForge source.
- `HMCLLocalizedDownloadListPage.ofCurseForgeMod` and `ofCurseForgeResourcePack` — the only two
  call sites that pass `modrinth = null` — reached `throw new AssertionError("Should not be here.")`.

Both factories now fall back to their Modrinth counterparts when CurseForge is unavailable. The
fallback lives in the factories rather than the constructor because the constructor has no
alternative repository to fall back to. With the fallback in place, no construction path can have
both sources null, so the assertion is unreachable.

The CurseForge API key is per-application and its terms prohibit public sharing, so unlike the
Microsoft OAuth client ID it cannot be committed to the repository.

## Verification

Performed against the real published artifacts of `v26.8-yuanli-3`, using the fork's own public
key and a verifier equivalent to `IntegrityChecker.verifyJar`:

| Artifact | Signature | `isSelfVerified()` |
| --- | --- | --- |
| `HMCL-CE-26.8-yuanli-3.exe` | present | `true` |
| `HMCL-CE-26.8-yuanli-3.jar` | present | `true` |
| `HMCL-CE-26.8-yuanli-2.exe` (before) | absent | `false` |

The released `assets/hmcl.properties` records `hmcl.version=26.8-yuanli-3`,
`hmcl.version.type=stable` and `hmcl.version.hash=2329477ca736bb27de17f56f91d8e6b912ed4e72`,
which matches the tagged commit.

Also checked: `checkstyleMain`, `checkTranslations`, and `CeBrandingTest` (3/3) pass, and the
version validator accepts `26.8-yuanli-N` while rejecting malformed tags, exercised in bash
rather than by inspection.

## Remaining Work

- Authenticode-sign the executable. This is the only lever left on third-party scanner results;
  upstream does not do it either.
- Supply `CURSEFORGE_API_KEY` once the key is approved, which re-enables the CurseForge source.
  Until then the Modrinth fallback stays active.
