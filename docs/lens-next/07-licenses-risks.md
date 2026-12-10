# Third-party provenance, licensing, privacy and risk register

## Policy
Do not copy a repo as a unit merely because root license is permissive. Each copied source, generated binary, shader, model, profile, calibration data, font, LUT, dataset and transitive dependency has its own provenance. Review before import, not after shipping. This is engineering guidance, not a legal opinion; owner selects project license before public distribution of new implementation. No LICENSE file identified at root of legacy snapshot; do not infer that public source implies permission to redistribute. Preserve existing obligations. Never relicense without rights.

## Inventory fields (required for admission)
ID, path, type, upstream project/URL, immutable revision, origin author, exact sha256 and size, code license SPDX, weight/data license separately, modifications, commercial/redistribution/derivative terms, attribution/NOTICE, source obligations, transitive deps, reviewer, evidence URL, state (allowed/conditional/blocked), release inclusion and reason. Use SBOM SPDX/CycloneDX for dependencies; retain human audit for assets. CI fail closed for unknown/blocked assets in production, placeholders, model mismatch. No secrets in manifests. Research-only downloads isolated, pinned, no weights uploaded to Actions artifacts or Releases unless permission proven; even research use must be allowed.

| Candidate | Current decision | Reason / prerequisite |
|---|---|---|
| bjzhou original Kotlin/GLES | Conditional | Apache-2.0 root with third-party exclusions; audit per file/commits and dependencies, retain license/NOTICE and modifications |
| bjzhou MGC resources, TFLite/binarypb, profiles | Blocked pending evidence | names/README not proof of Google/Adobe/vendor rights, avoid copying proprietary data or derived assets |
| LibRaw and bundled libraries | Conditional | choose exact version and applicable LGPL/CDDL or other terms, notices/linking obligations, prefer platform/API for MVP |
| eszdman | Reference only | GPLv3+, no literal code/shader port into permissive core; if adopting GPL choose explicitly with distribution review |
| Android API / own implementation | Preferred | use documented public API; no private vendor SDK/reverse-engineered blobs |
| HDR+ dataset | Conditional | CC BY-SA according to dataset page; attribution and derivative sharing, verify subset files |
| SIDD | Conditional | official site declares MIT; verify actual subset redistribution terms |
| Zero-DCE | Remove from new variant | upstream noncommercial notice conflicting with converter claims; no commercial release from this path |
| HVI CIDNet Generalization/SICE | Deferred | MIT declared upstream weights/code; archive exact notices and revisions, separate optional restoration after baseline |
| LiteIE/SCI/IAT/NAFNet/U2Net/AdaptivePhotoNet | Deferred | not necessary for MVP; checkpoint provenance/terms and device value need review; no assumed redistribution |
| DarkIR-M | Deferred | official weight card CC BY 4.0, code MIT; comply with attribution, license and changes if reused; not needed by core |
| Depth models, portrait | Deferred | no neural dependence; verify exact small checkpoint and rights if later needed |

## Risk register
| ID | Risk | Likelihood/impact | Mitigation / trigger | Owner role |
|---|---|---|---|---|
| RK01 | HAL rejects simultaneous RAW+preview+JPEG | high/high | probe combinations and fallback same session; M0 exit on real evidence | capture |
| RK02 | memory spikes at 12MP | high/high | cap by real stride/budget, pool/stream/tile, reject admission, leak stress | native |
| RK03 | Mali driver fails shader/format | medium/high | capability + actual dispatch test, CPU fallback, explicit backend | GPU |
| RK04 | ghost/blur in motion | high/high | short anchor, calibrated motion, robust local weights, fallback, replay | temporal |
| RK05 | color wrong / double AWB | high/high | linear domain contract, metadata, ColorChecker, independent reader | color |
| RK06 | clipping irreversible | high/high | acquisition exposure, saturation masks, no invented recovery | capture/ISP |
| RK07 | dataset leakage or biased tuning | medium/high | split by scene/device, frozen held-out tests, preregister | QA |
| RK08 | unlicensed code or weights | high/high | admission manifest, legal review, no MGC/GPL transplant without decision | owner/reviewer |
| RK09 | iPhone hardware advantages inaccessible | high/high | defined strata, match framing, same-device A/B, no unconditional claims | product/QA |
| RK10 | vendor extension advertises but fails | medium/high | configure/test separate route, timeout and basic fallback | capture |
| RK11 | timebase mismatch gyro/RAW | high/high | timestamp source and calibration; disable gyro if unknown | capture |
| RK12 | thermal/power degradation | high/high | measured workload budgets, adaptive frame count, cooldown test | performance |
| RK13 | user photo/metadata leakage | medium/high | offline, opt-in/redacted logs, private dirs, artifact allowlist | privacy |
| RK14 | scope creep from experiments | high/high | phase gates, no new model before M4, single decision log | lead |
| RK15 | legacy production disruption | medium/high | isolated branch/app ID, no main edits, no publish, rollback tag | release |
| RK16 | untrusted archives/inputs | medium/high | strict schema/hash/size/path checks, fuzzing, no arbitrary pickle | security |
| RK17 | unsupported DNG/gain map semantics | medium/high | independent reader/metadata roundtrip, only valid outputs | export |
| RK18 | missing physical access | high/high | emulator only lifecycle, owner-assisted physical protocol, explicit blocked tasks | QA |

Review each milestone; unresolved high-impact risk blocks promotion. Track owner/status/evidence in task issue; don't label resolved based only on documentation.

## Privacy and secure engineering
No network for capture/reveal; model downloads only optional future mode, with manifest and user consent. Camera permission minimized, no GPS unless explicit, no background camera unless legitimate UX/OS requirements. Clear temp files by quota/TTL, no auto-delete original. Do not store face embeddings in diagnostics. Redact serial, account, file paths, GPS, photos from logs; public fixtures only. Pin dependency revisions and actions, least privilege, no tokens in command/log/cache, validate inputs and integer arithmetic. Do not access camera via root or bypass privacy/SELinux. Production and research storage/signing/release channels separate.
