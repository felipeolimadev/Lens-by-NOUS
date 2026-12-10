# Architecture decision records

All decisions provisional until validation evidence. Date 2026-12-10.

| ADR | Decision | Alternatives / reversal |
|---|---|---|
| ADR-001 | New branch, isolated engine; preserve legacy main and UI identity | full fork loses control/provenance; gradual legacy refactor risks mixing paths; revisit if isolated build untenable |
| ADR-002 | Camera2 public API primary; CameraX/OEM safe fallback | no private vendor keys/root; if raw combination fails, use tested fallback |
| ADR-003 | RAW before tone/ML; single RAW valid | mandatory multi-frame too costly; if no RAW available use ISP-domain YUV/JPEG |
| ADR-004 | CPU reference first, native tiled/streaming production | full-image dense arrays fail memory budget; GPU parity checked stagewise |
| ADR-005 | GLES first candidate, Vulkan spike after measured evidence | two production backends premature; change if Mali/Adreno compatibility/performance demands |
| ADR-006 | No mandatory ML runtime or new models in core | optional post-ISP plugin after M4 and audit, only if objective+blind benefit |
| ADR-007 | Source selection: bjzhou permissive file-by-file only; eszdman conceptual reference | whole fork and GPL adoption require explicit licensing decision |
| ADR-008 | Same-shutter evidence and typed buffer ownership | JPEG then separate raw not considered identical moment; no fake fusion |
| ADR-009 | QualityGate per stage/domain, not OEM pixel similarity | preserve P1 for SDR diagnostics; raw output judged by signal and artifacts |
| ADR-010 | Test claims by evidence level and frozen heldout | CPU proxy and synthetic insufficient; iPhone claim requires physical paired trial |
| ADR-011 | Offline privacy, explicit replay export | no background upload or private telemetry |
| ADR-012 | Temporary next app ID and separate CI (publication exception in ADR-016) | user data/signing remain untouched; production migration only by approval |
| ADR-013 | iPhone 17 Pro first fixed competitor, not claim latest | revise preregistered before collection if other physical model available |
| ADR-014 | Keep legacy code for comparison until new slice proven; remove obsolete deps from new variant | not destructive rewrite or simultaneous architecture migrations |
| ADR-015 | NOUS Design System is sole visual authority; missing reusable UI is contributed upstream and consumed via published Maven artifact | Product-specific composition stays in Lens; no local visual fork; upstream visual approval and compatibility required |
| ADR-016 | Owner approved automatic public experimental prereleases from lens-next/raw-first after CI validation | Unique lens-next-ci-run-attempt tag; exact source SHA, verified APK digest/signature, build metadata; never latest/stable; no changes to legacy release flow or signing credentials. Superseded signing detail in ADR-018. |

| ADR-017 | Runtime capability and resource negotiation, not a device whitelist | Poco is a reference fixture only. Discover per-camera metadata/streams, plan from live memory, verify actual sessions and capture; GPU and thermal probes and bounded fallback required in later tasks. Model-specific calibration is optional and must never substitute for detection. |

| ADR-018 | Use existing universal NOUS Bitwarden signing identity for Lens Next APKs | Same verified PKCS12 certificate as legacy, distinct application ID. Fail closed on missing secrets/mismatched signer; check again before publishing. Previous runner-signed lab APKs require one-time migration after exporting diagnostics. No key rotation. |

For changes add ADR-NNN with context, considered options, evidence, decision, consequences, reversibility and affected tasks. No undocumented threshold changes after heldout lock.
