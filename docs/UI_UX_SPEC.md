# Pocket Agy — Android UI/UX Specification

## 1. Design Philosophy

Pocket Agy aims for the tactile precision, typographic clarity, and effortless speed of the **Gemini**, **ChatGPT**, and **Claude** Android apps—while adapting **Antigravity 2.0's** multi-project, multi-session, artifact-rich agent workflow cleanly to one-handed mobile ergonomics.

### Core UX Pillars
1. **Editorial Clarity over Visual Clutter**: Full-width assistant prose, crisp spacing, hairline borders (`1dp`), and zero noisy drop shadows.
2. **Fluid Edge-to-Edge Geometry**: Full `enableEdgeToEdge()`, translucent system bars, smooth `imePadding()` composer lift, and predictive back gestures.
3. **Antigravity 2.0 Native Mental Model**: Projects contain Sessions; every Session produces Artifacts, Modified Files, Subagents, and Background Tasks accessible in one tap.
4. **Honest Status & Effortless Recovery**: Real-time `RUNNING` pulses, live 5h/Weekly quota awareness, explicit engine capability pills (`Live Agy 2.0` vs. `Interactive ACP`), and instant reconnect catch-up.

---

## 2. Color System & Theme Modes

Users can switch themes anytime in **Settings → Appearance**:

| Theme Mode | Canvas | Elevated Surface | Composer / Pill | Hairline Border | Primary Text | Secondary Text | Primary Accent |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Obsidian Dark (Default)** | `#0D0E11` | `#15171C` | `#1C1F26` | `#262A34` | `#F1F3F6` | `#9BA3B0` | `#7C9BFF` |
| **Pure OLED Black** | `#000000` | `#0B0C0F` | `#14161C` | `#20242E` | `#F5F7FA` | `#8E96A4` | `#88A4FF` |
| **Clean Light** | `#FAFAFC` | `#FFFFFF` | `#F1F3F7` | `#E2E6EE` | `#111318` | `#5B6270` | `#3B5BDB` |
| **Material You (Opt-In)** | Dynamic M3 tonal palette (Android 12+) paired with dark/light system mode |

### Semantic Status Tokens
- `Running / Live Pulse`: `#4ADE80` (emerald) or `#7C9BFF` (animated breathing dot)
- `Warning / Laptop Approval Needed`: `#FBBF24` (amber)
- `Error / Failed Tool`: `#F87171` (coral red)
- `ACP Interactive Badge`: `#A78BFA` (soft violet)

---

## 3. Navigation Architecture & Screen Map

### 3.1 Left Modal Navigation Drawer (Adapted from Antigravity 2.0 Desktop)

Opened via top-left menu icon or **left-edge swipe** (matching ChatGPT & Claude Android ergonomics):

```text
┌────────────────────────────────────┐
│  [A]  Pocket Agy      [● 192.168]  │  <- Brand mark + live host status pill
│  ┌──────────────────────────────┐  │
│  │  🔍 Search chats & projects  │  │  <- Instant local + bridge filter
│  └──────────────────────────────┘  │
│  ┌──────────────────────────────┐  │
│  │  +  New Conversation         │  │  <- Prominent pill CTA (Antigravity style)
│  └──────────────────────────────┘  │
│                                    │
│  PROJECTS                     [≡]  │  <- Filter/sort sheet (Recent / Pinned / Engine)
│                                    │
│  ▾ 📁 agy-crowd-control            │  <- Collapsible project container
│      ● Result Evaluation...   2h   │  <- Pulsing dot if RUNNING + relative time
│        Raven Telemetry...     2d   │
│  ▾ 📁 .ThisCrowd                   │
│        GitHub TornHarness...  3h   │
│        Harness Remediation.. 10h   │
│        Show 46 More                │  <- Inline expansion (page size 6 -> +20)
│  ▸ 📁 KKCompanion             (11) │  <- Collapsed state shows count
│                                    │
│  ────────────────────────────────  │
│  QUOTA  5h: 77% · Weekly: 66%      │  <- Compact twin progress bars (tap for details)
│  ⚙  Settings                       │  <- Settings & Host Pairing
└────────────────────────────────────┘
```

- **Long-press on any session row** opens a haptic Material 3 ModalBottomSheet with: **Pin / Unpin**, **Star / Unstar**, **Rename**, **Archive**, and **Delete** (destructive confirmation).
- **Phase 2 Navigation Slots** (architected in drawer structure, activated in V1.1): `Automations`, `Plugins / Crowd-Control Monitor`.

---

### 3.2 Top App Bar & Chat Canvas

#### Top App Bar (Clean, Uncluttered — 56dp)
- **Left**: Drawer menu button (with tiny active-running badge if another session is running).
- **Center**: Two-line compact header:
  - Line 1: Active conversation title (or project name on new chat), single-line ellipsized.
  - Line 2: Subtle metadata pill: `Project Name · Live Agy 2.0` (or `Interactive ACP`) + pulsing status indicator when running.
- **Right**: **Overview Panel** button (shows subtle badge count when Artifacts or Subagents exist) + `+` quick new chat button.

#### Chat Canvas (`LazyColumn`, `reverseLayout = false`, smart bottom anchoring)
- **Empty State Hero**: Centered minimal Antigravity mark, active Project selector chip, Engine selector pill (`Live Agy 2.0` default | `Interactive ACP`), and 2–3 subtle contextual suggestion chips.
- **User Messages**: Right-aligned rounded pill container (`20dp` radius, `#1C1F26`), optional attached media thumbnails above text, tap/long-press to copy.
- **Assistant Responses (Full-Width Editorial)**:
  - **Thought Process Accordion**: Compact muted header (`Thought for 6s ▾`), collapsed by default after completion, live-expandable while active.
  - **Tool Execution Pills**: Compact inline pills (`Read README.md`, `Ran pnpm test · 0.8s ✓`), grouped cleanly when consecutive, expandable on tap to inspect command/args/output.
  - **Markdown & Code Blocks**: Clean headings, bullet lists, inline code pills, horizontally scrollable syntax-highlighted code cards with language badge + 1-tap **Copy** button (with haptic confirmation).
  - **Artifact Preview Cards**: Elevated surface card with file icon, title (`implementation_plan.md`, `walkthrough.md`), summary snippet, and tap-to-open full-screen Markdown/Code reader.
- **Status Banner (Live Agy 2.0)**: When a desktop thread is running or awaiting laptop input, displays a sleek dismissible status strip above the composer (`Running on 192.168.1.6...` or `Awaiting confirmation on Antigravity Desktop`).

---

### 3.3 Floating Pill Composer

Pinned smoothly above the keyboard (`imePadding()`), floating with `12dp` horizontal margins and `24dp` corner radius:

- **Top attachment tray** (only visible when images/files are attached): horizontal thumbnail strip with remove `×` buttons.
- **Input field**: Multiline auto-growing `BasicTextField` (1 to 5 lines), placeholder `Message Antigravity...`. Typing `/` opens a smooth **Slash Command Picker** popup above the composer; typing `@` opens a **Context Mention Picker** (project files/conversations).
- **Bottom Action Row** (inside the pill):
  - Left: `+` Attach (Camera / Photo Picker / File Picker) · **Model & Effort Chip** (e.g. `Gemini 4 Neon · XHigh ▾` — dynamically fetched from host, never hardcoded).
  - Right: **Voice Dictation** mic button (Android on-device `SpeechRecognizer` with live waveform pulse) · **Send** circular accent button (morphs into **Stop** square icon on ACP active turns).

---

### 3.4 Mobile Side Pane → One-Handed Overview Bottom Sheet

Maps Antigravity 2.0 Desktop's right-hand **Overview Panel** into a thumb-friendly `ModalBottomSheet` (half-expanded → full-expanded):
- **Artifacts**: Tap any plan, walkthrough, or report to open full-screen formatted viewer with Copy & Share.
- **Modified Files**: List of changed file paths with `+added / -deleted` indicators (Phase 2 adds full inline diff viewer).
- **Subagents & Background Tasks**: Live running status pills and summaries.
- **Session Info**: Engine type (`Live Agy 2.0` vs. `Interactive ACP`), Project folder path on host, token usage stats, and capability flags.

---

### 3.5 Interactive ACP Sheets (ACP Sessions)

- **Tool Permission Sheet**: Non-dismissible bottom sheet showing tool name, command/file diff preview, and tactile **Allow** / **Deny** action buttons with haptic feedback.
- **Elicitation / Question Sheet**: Native single-select or multi-select option list for `ask_question` prompts, plus free-text "Other" input.

---

### 3.6 Onboarding & Pairing Flow

First launch presents a crisp 2-step flow:
1. **Connect Host**: Auto-discovers `_pocket-agy._tcp.local` on LAN and pre-fills default `http://192.168.1.6:7842` (editable for custom IPs or future Tailscale/Cloudflare HTTPS URLs).
2. **Pair Device**: Choose **Scan QR** (from `http://192.168.1.6:7842/pair`) or **Enter 6-Digit PIN** → verifies handshake → transitions smoothly into the synced Chat Canvas.

---

## 4. Motion & Haptics Guidelines

- Use spring physics (`Spring.DampingRatioNoBouncy`, `Spring.StiffnessMediumLow`) for sheets, accordions, and scroll-to-bottom FAB.
- Trigger `HapticFeedbackType.LongPress` / `TextHandleMove` sparingly on: message submit, code copy, drawer long-press menu, tool approval decision, and voice dictation start/stop.
- Target **60/120fps** during active streaming: throttle Markdown re-parse updates to ~60Hz frames and use immutable snapshot models with stable `LazyColumn` keys.
