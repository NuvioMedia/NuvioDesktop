# Nuvio Desktop on Steam Frame — early alpha review kit

This kit contains the architecture patch from the proof of concept, a **candidate native ARM64 build recipe**, a user-local test installer, the original cross-build helper sources for reference, and a proposed PR description. It does not contain an executable distribution, signing material, service keys, private add-on data, system logs, device identifiers or user settings. All code is based on the public GPLv3 upstream project; see LICENSE.

Upstream: https://github.com/NuvioMedia/NuvioDesktop  
Base: https://github.com/NuvioMedia/NuvioDesktop/tree/1d282e566d35438e20906bf5e71ac8cabef03797 (0.1.45-beta)  
Related proposal: https://github.com/NuvioMedia/NuvioDesktop/issues/1219

## 1. Build from source (preferred candidate route)

Use a dedicated native aarch64 Linux build machine, ARM VM, or ARM CI runner. Do not install development dependencies into the Steam Frame's immutable SteamOS. The original successful artifact was cross-assembled on x86_64; the native route below is intended for independent reproduction and **has not yet been executed end to end**.

Install a native JDK 25 (e.g. an official Temurin ARM64 build); ensure `JAVA_HOME` and PATH point to it. The upstream Gradle wrapper uses Gradle 9.4.1. A recent Debian/Ubuntu ARM64 builder with appropriate development libraries is a reasonable starting point:

```bash
sudo apt update
sudo apt install git build-essential pkg-config file python3 \
  libmpv-dev libwebkit2gtk-4.1-dev libgtk-3-dev libx11-dev \
  libxcomposite-dev libxext-dev libgstreamer1.0-dev \
  libgstreamer-plugins-base1.0-dev
```

Use your distribution's equivalent packages if necessary. If the Gradle configuration requests an Android SDK, follow upstream's documented SDK requirement locally; do not add unneeded signing or release credentials. The actual desktop build used public Maven/Gradle dependencies.

With this review kit extracted:

```bash
git clone https://github.com/NuvioMedia/NuvioDesktop.git upstream
git -C upstream checkout 1d282e566d35438e20906bf5e71ac8cabef03797
bash ./build-arm64.sh ./upstream
```

The script applies the architecture patch and invokes the standard `:composeApp:createReleaseDistributable` task, checks the ARM64 app launcher and player bridge, and prints the output directory. A native build avoids the x86 binary substitutions required by the original experiment. Cross-compilation helper details are below for reviewers.

### Cloud login configuration

The build can be compiled with a comment-only `local.properties`. This will not configure the hosted account service. For normal cloud sign-in, follow the upstream project's documented runtime configuration for the service you are authorized to use. The pinned build accepts `NUVIO_SUPABASE_URL`, `NUVIO_SUPABASE_ANON_KEY` and optional `NUVIO_SUPABASE_FALLBACK_URL` from local.properties or the build environment. Use only the developer-approved public client configuration for that service; do not use an admin/service-role key or copy another user's login/session. Do not commit local.properties or generated runtime config. Sign in normally on the headset. For any independent playback test use publicly licensed or locally generated silent content.

If testing with an existing service account is not feasible, the build and local UI/native bridge tests are still useful.

## 2. Transfer and test on Steam Frame

Archive only the fresh output app directory from step 1 (not your source checkout, Gradle cache, user home, credentials, or local.properties); transfer it to the headset through your chosen trusted file-transfer method and extract in your user's Downloads folder. Transfer this kit's `install-frame-alpha.sh` as well.

In a Frame desktop terminal verify `uname -m` reports aarch64. The original working prototype used installed GNOME 51 and Flathub's ARM64 mpv libraries. Check first; if needed install the user-local dependencies:

```bash
flatpak remote-add --user --if-not-exists flathub https://dl.flathub.org/repo/flathub.flatpakrepo
flatpak install --user flathub org.gnome.Platform//51 io.mpv.Mpv
```

The user-local test installer is adapted from the working prototype and uses the same runtime/graphics approach; exact fresh native-build compatibility is not yet proven. It makes a separate alpha launcher and state directory, refuses to overwrite existing paths, and does not alter SteamOS or an existing Nuvio installation.

```bash
bash ~/Downloads/install-frame-alpha.sh ~/Downloads/Nuvio
```

Adjust the final directory to the extracted fresh app image. Launch **Nuvio (Frame Alpha)** via the Frame's app shelf, or run `~/.local/bin/nuvio-frame-alpha`. The profile is intended to be isolated by explicit XDG directories and a dedicated Java Preferences directory. No session is transferred from another device. Do not redistribute copied Flatpak libraries or generated builds without reviewing their licenses and source requirements.

The launcher disables the Gamescope Vulkan WSI layer per process and selects OpenGL. For DISPLAY :0 or :0.0, it sets the tested AWT non-reparenting compatibility flag. These are provisional, Frame-specific workarounds. The Java Preferences path is a candidate login persistence fix, not a verified fix. The launcher requests graphics-device access only; it does not enable a hardware decoder or grant access to all devices.

## 3. Independent validation checklist

- Confirm standalone app opens without a PC; UI renders across the entire app-shelf surface and is responsive.
- Test desktop launch separately; report compositor and actual window size if needed.
- Play a synthetic/local silent H.264 720p test clip, then 1080p and increasingly demanding 4K clips. Record resolution, codec, bitrate, observed dropped frames and CPU load (no private stream URLs).
- Test normal sign-in in your own account. Close and reopen, then power-cycle; verify whether the login survives. Do not share authentication logs, tokens or database contents.
- Test a synthetic catalog with two entries sharing a display name, and repeated refresh/sign-in. A duplicate display name is not necessarily a duplicate internal ID; if the crash occurs, report only a redacted exception type/stack frames and synthetic input.
- Validate audio, subtitles, HDR and hardware decoder support separately; do not treat successful low-resolution playback as proof.
- For a shareable bug report include only the public commit ID, architecture, relevant app/runtime version, synthetic reproduction and redacted error text.

Example locally generated silent test clip on an FFmpeg-equipped development machine:

```bash
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 -t 12 -c:v libx264 -pix_fmt yuv420p -an test-720p.mp4
```

The supplied reference fixture server can serve synthetic test content locally if needed. No external or private catalog configuration is needed for a local media test.

## 4. Original cross-assembly route (review reference)

The proof-of-concept artifact was made by compiling the desktop application from the pinned source on Linux x86_64, then cross-building the actual JNI and vendored GStreamer bridges with the Debian aarch64 compiler and ARM64 development sysroot. The local unsigned application jars were adapted to contain ARM64 bridges, Skiko 0.156.1 ARM64 and Sherpa ONNX 1.13.8 ARM64, plus an official Temurin 25 native JDK. Unsupported x86-only torrent/Usenet binaries were omitted, not replaced.

Reference sources in `reference/arm64/` preserve this experimental method. They assume manually staged directories rather than download dependencies automatically. For an advanced reproduction stage the x86 Gradle app build at `reference/upstream/composeApp/build/compose/binaries/main-release/app/Nuvio`, extracted matching distribution ARM64 development packages at `reference/arm-sysroot`, x86 compiler tools at `reference/cross-tools`, host native libraries at `reference/native-sysroot`, and the x86 JDK path referenced in the cross-build script. Supply the verified ARM64 JDK at `reference/arm64/jdk25` and the official Skiko and Sherpa jars named in the assembler. Run the reference cross-build script then the assembler. This was a developer workaround, not a general supported cross-build pipeline; native compilation is the intended review path. No prebuilt runtime, machine logs, proprietary content, or raw environment snapshots are distributed.

## Scope of review

Start with `gradle-arm64.patch`, which was checked against the exact pinned upstream Gradle file. The launcher and installer are optional test helpers, not proposed changes to every Linux installation. The upstream issue's ARM64 Flatpak/CI proposal is complementary; a release-ready Flatpak has not been produced or verified here. See PR-DRAFT.md for precise results and remaining problems.
