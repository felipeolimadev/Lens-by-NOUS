# Lens Next: NOUS Design System integration

Owner directive: 2026-12-10. Applies from M0, including laboratory screens, not only M4. ADR-015. The legacy Lens palette and component specifications are historical; current shared library is authoritative. No separate visual system.

## References
- [NOUS repository](https://github.com/felipeolimadev/Design-System-NOUS)
- [Design rules](https://github.com/felipeolimadev/Design-System-NOUS/blob/main/docs/DESIGN.md)
- [Component inventory](https://github.com/felipeolimadev/Design-System-NOUS/blob/main/docs/COMPONENTS.md)
- [Contribution workflow](https://github.com/felipeolimadev/Design-System-NOUS/blob/main/docs/COMPONENT-CONTRIBUTION.md)
- [Consumer rules](https://github.com/felipeolimadev/Design-System-NOUS/blob/main/docs/CONSUMER-AGENTS.md)
- [Validation](https://github.com/felipeolimadev/Design-System-NOUS/blob/main/docs/VALIDATION.md)
- [Integration](https://github.com/felipeolimadev/Design-System-NOUS/blob/main/docs/INTEGRATION.md)

Read the pinned version and actual source before use. Reviewed upstream main snapshot: 2e465e7c912fdabebb0487bb810fb530ccd58ae1; this is an audit reference, not an instruction to freeze forever.

## Ownership
| Shared NOUS library | Lens |
|---|---|
| Theme, tokens, materials, motion and icons | Camera2 preview surface and session |
| Reusable buttons, selection controls, dialogs, sheets, actions, layouts | Camera-specific arrangement of shared controls |
| Generic reusable shutter-style or dial/slider primitive, if a genuine gap is confirmed | Exposure/ISO logic, shutter command, histogram data, focusing and gesture semantics specific to capture |
| Generic status/feedback components | Gallery data, photo comparison state, navigation and persistence |

Do not assume these examples are existing public APIs. Inventory first. Use NousTheme, available shared tokens and components, appropriate semantic Material 3 primitives; no separate palette or local replacement of a shared primitive. Camera-specific layouts remain compositions in Lens, not duplicates of reusable controls. Camera preview and photographs are color-managed content, not tinted by theme. Floating controls over bright/dark photos need contrast and an opaque accessibility fallback; central material policy decides optics. No direct Haze dependency for shared UI.

## Missing reusable component
1. Identify gap in public inventory and source at pinned version; prefer slots, composition or compatible extension.
2. Propose a generic API and state contract in the upstream repository; no camera engine state, storage, permissions or navigation in library.
3. Work on a Design System contribution branch. Follow upstream tokens, accessibility, naming, testing and compatibility rules. Add actual catalog example, Compose previews, state tests and docs/changelog.
4. Present real rendered light/dark and alternate-state evidence to owner; validate optical effects on physical hardware and opaque fallback. Do not merge/release an unapproved visual change. Continue independent work if approval is pending.
5. After approval, follow upstream publication workflow and verify successful main package, version and source SHA. Sync consumer pin and compile against published Maven artifact; no local copies, composite build, mavenLocal or stale pin.
6. Validate Lens integration and remove any approved temporary adapter. Report blocked dependencies explicitly.

## Consumer acceptance
- Root UI NousTheme; all shared visual foundations from public library; no local hex/token duplication, direct optical tuning or parallel component implementation.
- Inspect actual Compose previews and device/emulator screenshots for light/dark, bright/dark viewfinder, permission/error/capture/processing states, landscape, RTL, 200% text, TalkBack, keyboard/focus as applicable, reduced motion/transparency and 48dp minimum touch target.
- Verify no frame pacing degradation from UI effects, no obstruction of camera controls, no preview color transformation caused by UI theme.
- Commit verified remote dependency lock; build with established sync policy and refreshed dependencies. Keep Lens Next experimental builds on the ADR-016 prerelease channel only; no stable release, main change or unrelated library edit without authorization.
- Document screen-to-component inventory, any upstream contribution and validation evidence. This is mandatory for A07 and every earlier UI task.

No new components implemented or published by this planning document. Their necessity must be established during implementation.
