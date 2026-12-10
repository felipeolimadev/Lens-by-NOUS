# Roadmap: gate-driven delivery

No dates or velocity invented. Sequence is evidence-driven; work packages may proceed in parallel only if interfaces and test fixtures agreed. Product owner approves each gate and priority. Estimated scope is not a delivery promise.

| Milestone | Objective | Exit evidence | Blocked by |
|---|---|---|---|
| M0 Foundation/probe | New isolated build, capture contract and physical capability truth | docs reviewed, legacy baseline pinned, next debug variant, probe JSON, JPEG and RAW capture evidence on Poco or explicitly blocked RAW route, no stable release | owner device access |
| M1 Single RAW | Correct full-size development and storage | RAW16 at supported native size, matched metadata, independent DNG read, CPU reference + charts, 100 shots, memory profile | M0 |
| M2 Temporal HDR | Robust multiframe with bounded memory | 2/4/6 as supported, alignment/deghost, noise model and matched exposure gains, replay, no OOM/ghost regression | M1 |
| M3 GPU | Production-capable acceleration | CPU parity, real Mali/Adreno smoke, p95 latency/memory, context recovery, thermal stress | M1 contracts; M2 reference |
| M4 Auto | Reliable natural point-and-shoot | route policy based on capture features, ZSL if feasible, tone/color, fallback, preview/gallery integration, offline | M2/M3 |
| M5 Competitive qualification | Demonstrate improvement versus OEM and defined iPhone | held-out/blind protocol, uncertainty, stability, license/security audit, owner acceptance | M4 + device access |
| M6 Extensions | Ultra HDR, additional lenses/front, Pro/DNG UX, optional SR/restoration | individual ADR, evidence of benefit, compatible outputs, no regression | M5 or separate approval |

## Workstreams
Capture and metadata (camera team); math and sensor calibration (imaging); GPU/NDK (performance); storage/UX (app); QA/CI (validation); provenance (reviewer). Roles not assigned people. Each task uses ID in TODO, immutable inputs, tests and report. Cross-stream decisions in 09-decisions.md. No new feature in Auto without holdout result.

## First vertical slice
1. Read-only inventory legacy, pin toolchain, create next variant and branch-only experimental build and prerelease workflow.
2. Pure FrameLease/metadata/capability contracts + deterministic fakes; no old ModelRouter dependency.
3. Camera2 preview/JPEG and probe with exact camera ID. Capture one RAW16 where supported, persist opt-in test DNG locally, verify timestamp and dimensions.
4. Native CPU unpack/black/white/CFA and simple demosaic/render at full size with tiles; compare reference and DNG reader.
5. Profile 20 then 100 shots, compare OEM JPEG, release memory. Only then choose merge implementation.
Stop and document if actual HAL doesn't support needed combos; safe fallback is a success for compatibility, not proof of raw imaging.

## Decision checkpoints
M0: approve actual camera format and budget; M1: approve color/noise math; M2: accept matched exposure/ghosting gains; M3: choose GLES vs Vulkan based on actual profiler; M4: approve Auto scene policy and latency; M5: confirm or reject competitive claim. Do not use main as experimental integration lane. PR or branch review when owner asks, no force push. Preserve sign keys and user's data.
