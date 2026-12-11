# F10/F13: laboratory persistence regression

## Implementation
- Reference JPEG capture list derives from committed, app-owned MediaStore images in Pictures/LensNext. The live actor counter is not the persisted source of truth.
- Guided sessions use guided-validation/active-v1. On the first opening, the newest legacy session containing photos is moved on the same filesystem; other legacy directories remain intact and appear as archived photos. Archived photos do not silently count toward the active protocol or its export. If no photo run exists, the newest populated metadata run is selected. Each new attempt records the capture APK version; older attempts inherit their original session version. Export records its own APK version separately.
- Journal matched JPEG metadata before atomic JPEG writing; reopening can recover a readable, length-matched file without inventing latency or memory data. Unlinked JPEGs are visible and included separately in the active ZIP, but never counted as verified steps.
- Both modes offer a bounded-decoding photo grid and larger preview. The guided view also shows three recent photos. No additional media permission, uploads, signing changes or main branch changes.

## Acceptance (not yet verified on hardware)
1. Install over the existing APK; do not uninstall or clear data. Record previous counts.
2. Capture three JPEGs in each mode, reopen, background/foreground, rotate, and force-stop then reopen. The count and grid must reflect the files that finished writing. A capture interrupted before it finished must not be counted as verified.
3. Install a higher version over the same package. Guided progress and JPEG gallery must persist; any separately archived older sessions remain visible.
4. Open thumbnails and a larger preview, verify EXIF orientation and grid scrolling. Check empty/error, dark/light and large font states. Check Android gallery still contains normal JPEGs.
5. Export the guided ZIP. Verify photo hashes, original capture versions, recovered flags, and that archives and unlinked files do not inflate the protocol count.

Automated JVM coverage: stable path and migration with retained archives. Actual CI, Compose rendering and physical lifecycle checks must be reported separately.
