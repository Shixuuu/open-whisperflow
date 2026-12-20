# Open WhisperFlow — UI & Visual Design Spec

Design direction: **Notion / obsidianui.dev** inspired for app screens (quiet, crisp, hairline-bordered, monochrome chrome with restrained blue accent). **Pure transparent canvas** for the dictation overlay — no modal box, no dimming curtain over the user's app.

---

## 1. App Design Tokens (`org.openwhisperflow.app.ui.theme`)

### 1.1 Color Palette

Follows system Light / Dark mode automatically.

| Token | Light | Dark | Usage |
|-------|-------|------|-------|
| `canvas` | `#FFFFFF` | `#191919` | Primary screen background |
| `surface` | `#FBFBFB` | `#202020` | Cards, row surfaces, sheets |
| `surfaceSubtle` | `#F6F7F9` | `#262626` | Active chip background, input wells |
| `surfaceHover` | `#EFEFED` | `#2F2F2F` | Pressed/ripple tint |
| `border` | `#29373530` (`rgba(55,53,47,0.16)`) | `#373737` | All `1dp` hairline borders |
| `borderStrong` | `#40373530` | `#4A4A4A` | Focused input / selected card border |
| `textPrimary` | `#373530` | `#E6E6E6` | Headings, primary labels |
| `textSecondary` | `#787774` | `#9B9B9B` | Metadata, sizes, subtitles |
| `textTertiary` | `#9B9A97` | `#6E6E6E` | Hints, disabled text, rate-limit note |
| `accent` | `#2383E2` | `#3B82F6` | Primary action, active model indicator |
| `accentSubtle` | `#1F2383E2` (`12%`) | `#293B82F6` (`16%`) | Active badge fill |
| `success` | `#0F7B6C` | `#4DAB9A` | Ready / granted dot indicator |
| `warning` | `#D9730D` | `#E9A04A` | Rate-limit / missing permission dot |
| `danger` | `#E03E3E` | `#EB5757` | Failed download / invalid import |

Zero drop shadows inside the app. Elevation is expressed strictly through subtle surface shifts and `1dp` hairline borders.

### 1.2 Typography

System sans-serif (`FontFamily.SansSerif`, matching Inter/Roboto cleanly with zero extra font bloat; monospace `FontFamily.Monospace` strictly for sizes, quant badges, and repo IDs).

| Style | Size / Line Height | Weight | Tracking | Usage |
|-------|--------------------|--------|----------|-------|
| `screenTitle` | `22sp / 28sp` | SemiBold (`600`) | `-0.3sp` | Top title ("WhisperFlow", "Models") |
| `sectionLabel` | `12sp / 16sp` | Medium (`500`) | `+0.4sp` | Uppercase quiet section headers |
| `cardTitle` | `15sp / 20sp` | Medium (`500`) | `-0.1sp` | Model name, setup row title |
| `body` | `14sp / 20sp` | Normal (`400`) | `0sp` | Descriptions, empty states |
| `meta` | `12sp / 16sp` | Normal (`400`) | `0sp` | File size, license, rate-limit notice |
| `badge` | `11sp / 14sp` | Medium (`500`) | `+0.1sp` | Quant (`int4`, `int8`), `Streaming`, `Ready` |

### 1.3 Spacing, Radii, Controls

- **Grid:** `4dp` base unit (`4 / 8 / 12 / 16 / 20 / 24 / 32dp`).
- **Screen horizontal padding:** `20dp`.
- **Card radius:** `8dp` with `1dp` `border` stroke and `14dp`–`16dp` internal padding.
- **Chips / badges:** `4dp` radius, `1dp` `border`, horizontal padding `6dp`, vertical `2dp`.
- **Primary / secondary pill buttons:** `9999dp` radius, `38dp`–`44dp` height (`minTouchTarget = 48dp`).

---

## 2. App Screens (Minimal Two-Tab Structure)

Bottom navigation bar is intentionally ultra-quiet: `56dp` height, `1dp` top hairline border, **2 destinations only** — **Home** and **Models**.

### 2.1 Home / Status Screen

Everything needed to get working in under 60 seconds, with zero clutter:

1. **Top bar:** `WhisperFlow` title on left; small status dot + engine label on right (`Ready` green dot / `Warming` muted blue / `No model` amber).
2. **Active Model hairline card:**
   - Model name (default: `Cohere Transcribe 2.0 Nano`), mono badges (`int4`, `14 langs`, `458 MB`, `Default`).
   - Action link on right: `Change →` (switches to Models tab), or `Download (458 MB)` 1-tap button if no model is installed yet.
3. **Hero trigger action:**
   - Primary pill button: **`Test dictation overlay`** (launches real transparent overlay immediately).
   - One-line muted caption beneath: `Long-press power button anytime to dictate.`
4. **Setup checklist (hairline grouped list — 3 rows):**
   - `Microphone` — status dot (`Granted` / `Allow →`)
   - `Digital assistant` — status dot (`Default` / `Set default →` opens Android `ACTION_VOICE_INPUT_SETTINGS`)
   - `Accessibility paste` — status dot (`Enabled` / `Enable →` opens `ACTION_ACCESSIBILITY_SETTINGS`, caption: `Direct paste into apps; clipboard fallback otherwise`)
5. **Subtle footer row:** `Open source · Local only · Zero audio leaves device.`

Nothing else on Home. No transcripts log, no graphs, no promo banners.

### 2.2 Models Screen

1. **Top bar:** `Models` title on left; compact icon/text pill `Import` on right (opens SAF picker for user-downloaded HF files/folders).
2. **Segmented toggle (2 segments inside `surfaceSubtle` `8dp` track):**
   - `Curated` (loads instantaneously from bundled `catalog.json` — **0 network calls**)
   - `Hugging Face` (live searchable `pipeline_tag=automatic-speech-recognition` ONNX browser)
3. **Curated Tab:**
   - Quiet section header `READY TO USE` (bundled/installed models first with `Active` subtle blue dot + `Use` / `Remove` actions).
   - Quiet section header `RECOMMENDED` (**Cohere Transcribe 2.0 Nano int4 `458 MB`** pinned first as the `Default` recommended model with 1-tap download, plus official k2-fsa int8 `911 MB`, Zipformer EN `41.6 MB` & `69 MB`, Moonshine Tiny `119 MB`, SenseVoice `228 MB`, Parakeet v3 `641 MB`, Whisper Tiny `98 MB`).
   - Each card shows **at most**: Name, 1-line tagline, mono badges (`quant` · `size` · `langs`/`Streaming`), and **1 right-aligned action** (`Download`, `42%` thin horizontal progress bar + cancel icon, `Use`, or `Active`).
4. **Hugging Face Tab:**
   - Minimal `1dp`-bordered search field (`Search ASR ONNX models…`), debounced `400 ms`.
   - Compact optional key icon inside search bar trailing edge to enter/clear an optional `HF_TOKEN` (sheet with 1 password field + 1 sentence: `"Optional. Doubles API rate limit from 500 to 1,000 req/5 min and unlocks gated models."`).
   - Quiet inline status line when cached or rate-limited (`Cached · 304` or `Rate limited — retrying in 42s · showing cached results`).
   - Paginated list loading next page only on scroll via `Link: rel="next"`.
   - Incompatible non-ONNX/GGUF entries or missing `tokens.txt` repos show a muted `Unsupported in v1` badge instead of letting downloads fail blindly.
5. **Local Import Sheet (triggered by `Import`):**
   - Clean hairline picker offering `Select model folder` (`OpenDocumentTree`) and `Select model files` (`OpenMultipleDocuments`).
   - Shows detected architecture + quant badge + total size before committing copy.
   - Rejects `.gguf` / `.pth` / `.safetensors` clearly with one concise sentence explaining why (`"Sherpa-ONNX requires ONNX files + tokens.txt. GGUF isn't supported in v1."`).

---

## 3. Transparent Dictation Overlay (THE #1 Visual Acceptance Criterion)

**CRITICAL:** The underlying app MUST remain clearly visible through the overlay. Do NOT render a centered dialog, blurred backdrop, dark full-screen dimmer, or bottom card box.

```
┌─────────────────────────────────────────┐
│  • · : · • · : · • · : · • · : · • · :  │  <-- Animated blue dot-matrix wave
│ ·                                     · │      border hugging all 4 rounded
│ :      (Underlying app is 100%        : │      screen edges, reacting live
│ •       clearly visible here)         • │      to voice RMS amplitude
│ ·                                     · │
│ :                                     : │
│ •                                     • │
│ ·                                     · │
│ :   (subtle bottom scrim only:        : │
│ •    0% -> 56% dark blue-black        • │
│ ·    strictly behind text area)       · │
│ :                                     : │
│ •  I'm heading to the coffee shop     • │  <-- Bottom-anchored streaming text
│ ·  in about ten minutes               · │      with smooth per-word fade-in
│ :                                     : │
│ •         [×]          [ ◔ Send ↑ ]   • │  <-- Minimal bottom bar: subtle
│  • · : · • · : · • · : · • · : · • · :  │      cancel + pill Send w/ 5s ring
└─────────────────────────────────────────┘
```

### 3.1 Transparent Canvas & Scrim

- Window background: `Color.Transparent` (`#00000000`).
- **Top 70% of screen:** zero fill whatsoever — pure transparency over the user's app.
- **Bottom 30% readability gradient (soft feathered only):** `Brush.verticalGradient` from `Color.Transparent` (`0f`) → `Color(0x8F0A0E1A)` (`56%` dark midnight blue-black at the very bottom behind text & send button). Never a hard box edge.

### 3.2 Animated Blue Dot-Matrix / ASCII-Dot Wave Border

Rendered on a hardware-accelerated Jetpack Compose `Canvas` hugging the exact screen perimeter (inset `4dp`, matching device corner radius, respecting rounded screen corners smoothly).

- **Color Gradient Palette:**
  - Deep edge: `#1D4ED8`
  - Core wave: `#2563EB`
  - Bright crest: `#3B82F6`
  - Peak glow: `#60A5FA`
  - Shimmer tip: `#93C5FD`
- **Dot Matrix Grid:**
  - **2–3 concentric dot rings** along all four edges (top, right, bottom, left + rounded corners), spaced on a crisp `8dp`–`10dp` matrix pitch.
  - Each dot renders either a crisp circular dot (`drawCircle`) or micro ASCII-density glyph feel (`·` → `•` → `●` visually via stepped radius `1.1dp`..`3.6dp` and alpha `0.15f`..`0.95f`).
  - **Wave physics (60 fps via `withFrameNanos`):**
    - Travelling phase wave along normalized perimeter coordinate `u ∈ [0, 1)` using two summed harmonics: `w = 0.65 * sin(2π(u * 3 - phase)) + 0.35 * sin(2π(u * 7 + phase * 1.4))`.
    - Amplitude scales smoothly with `rmsNormalized`:
      - **Armed / silent listening:** gentle slow breathing wave (`thickness ≈ 2 rows`, alpha `0.28..0.55`, subtle deep blue `#1D4ED8`..`#3B82F6`).
      - **Active speech (`rmsNormalized` > 0.15):** lively higher-frequency crest blooming inward across `3–4` dot rows (`thickness` grows `18dp -> 44dp` with `rms`), bright cyan-blue crests (`#60A5FA`..`#93C5FD`) pulsing dynamically around the entire perimeter.
      - **Finalizing / Injecting:** calm rapid inward pulse settling smoothly to alpha `0f` as overlay dismisses.

### 3.3 Bottom-Anchored Streaming Text

- Anchored strictly at the **bottom** above navigation bar / IME insets (`padding(bottom = 84dp, start = 24dp, end = 24dp)`), NEVER vertically centered.
- `maxLines = 4` with smooth vertical scroll / top-edge alpha fade mask (`Brush.verticalGradient` fading oldest top line smoothly out when utterances exceed 4 lines).
- **Typography:** `20sp / 28sp`, Medium (`500`), color `#F8FAFC`, subtle dark drop shadow (`Shadow(color = Color(0xA6000000), offset = Offset(0f, 1.5f), blurRadius = 8f)`) so text stays legible even over bright white apps.
- **Per-word fade-in animation:**
  - Each newly appended `TranscriptToken` animates over `180 ms` (`FastOutSlowInEasing`):
    - `alpha`: `0f -> 1f`
    - `translationY`: `6.dp -> 0.dp`
  - Already-stable prefix tokens remain rock-steady at `alpha = 1f`, `translationY = 0.dp` (no flicker/bounce on re-decode).
- **Empty listening state:** Subtle quiet hint `"Listening…"` (`15sp`, `#CBD5E1` at `70%` alpha) resting at the exact same bottom anchor; replaced smoothly as soon as the first word arrives.
- **Armed / warming state:** Ultra-quiet `"Starting…"` only if `Engine` takes `> 250 ms` to become ready (usually invisible because engine is pre-warmed!).

### 3.4 Send Control & 5-Second Silence Cue

Positioned cleanly below the streaming text, aligned horizontally above the bottom dot border:

- **Left (quiet secondary):** Circular translucent cancel button (`36dp` visual, `48dp` touch target, fill `rgba(15, 23, 42, 0.45)`, `1dp` border `rgba(255,255,255,0.18)`, crisp `×` icon `#E2E8F0`).
- **Right (primary):** Compact pill **Send** button (`height = 40dp`, `48dp` touch target, radius `9999dp`, fill `#2383E2` at `92%` alpha when text is present, dimmed translucent when empty; label `Send` + upward arrow icon `↑`).
- **5-second silence auto-send visual cue:**
  - Invisible while speaking or during the first `1,000 ms` of silence (zero distraction).
  - Once `silence.shouldShowCue == true` (`1,000 ms -> 5,000 ms`), a sleek `2.5dp` glowing `#93C5FD` progress arc traces smoothly around the **Send** pill edge (or sleek inline circular ring inside the pill) draining from `100% -> 0%`, accompanied by a tiny subtle numeric countdown (`4s`, `3s`, `2s`, `1s`) right beside `Send`.
  - Speaking again immediately cancels the cue and resets smoothly to `100%` invisible.
- **Settling confirmation (`450 ms`):** On `CLIPBOARD_FALLBACK`, replace bottom text briefly with `"Copied to clipboard"` (`14sp`, `#E2E8F0`) before fading out cleanly. On `ACCESSIBILITY_NODE`, fade out swiftly so the user sees their text already sitting inside the app underneath.
- **Tap-outside dismissal:** Tapping the transparent upper canvas outside the text/controls dismisses cleanly (`CancelPressed`), returning control straight to the underlying app.

---

## 4. Accessibility & Motion Safety

- All overlay buttons preserve `>= 48dp` touch targets even when visually sleek.
- Content descriptions set on `Cancel`, `Send`, `Import`, `Download`, and model rows.
- Respect `Settings.Global.ANIMATOR_DURATION_SCALE` / reduced motion: when reduced motion is enabled, render static/gently pulsing blue dot-matrix border (no rapid travelling wave) and instant word appearance.
