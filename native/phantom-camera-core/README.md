# PHANToM Camera Core v0.1.0 — experimental
Shared local Rust/Kotlin camera processing prototype. Not published.

## Current contract
- CameraX 1.4.1; portrait 3:4; front live preview stays mirrored by PreviewView.
- No additional horizontal mirror of saved camera images. EXIF orientation 1–8 is applied.
- Center crop, no upscale, max 1200x1600, JPEG quality setting 92; Keeper thumbnail max 384x512 quality 80, derived from the processed main bitmap.
- Remaining landscape frame: clockwise 90° after EXIF, as in the previous GhostShift behavior. Verify on actual Keeper/front/back cameras.
- CameraX capture-ready callback starts a ViewModel-owned save before camera close animation finishes. Navigation, DB and folder policy remain app-specific.
- GhostShift starts front camera each time. Keeper retains existing lens persistence.
- No changes to gallery import or Smart Shave.
- Debug selects Rust, with optimized Android Bitmap fallback on unsupported JPEG/ICC or JNI failure. Release selects optimized Android until benchmark and quality acceptance. Neither app's stable version or release has been changed.

## Paths
GhostShift: C:\Project_winsurf\GhostShiftNative (base v1.68)
Keeper: C:\Project_winsurf\_backups\Keeper-stable-v149 (base v1.4.11; preserve AI models)
Do not overwrite the separate Time_Keeper Smart Shave Rust experiment.

## Build
Use the installed stable-x86_64-pc-windows-gnu Rust host (MSVC linker absent). Android NDK r28c installed via SDK Manager.
```powershell
$env:Path="$env:USERPROFILE\.cargo\bin;$env:Path"
cargo +stable-x86_64-pc-windows-gnu test --release --locked --offline
.\build-android.ps1
.\sync-android.ps1
```
Both apps: gradlew :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest --offline.
Test class: com.phantom.camera.core.CaptureProcessorDeviceTest. Check Android logs PhantomCameraCore and PhantomCameraBenchmark. Test timings are synthetic; real front/back camera shutter-to-DB and UI latency, output framing, EXIF, perceptual quality and memory still need measurement on physical Android. Do not publish based on compile success.

Dependencies are pinned in Cargo.toml/Cargo.lock: jpeg-decoder, jpeg-encoder, fast_image_resize, jni and transitive crates. Collect full license notices from cargo registry prior to distribution. JNI native ABI entry points and ELF load alignment (0x4000) verified on all four ABI artifacts. APK 16 KB zip alignment and older Android runtime compatibility still need validation.
