---
description: Flagship Android native UI/UX engineering standards (Gemini, ChatGPT, and Claude Android caliber) for Pocket Agy.
---

# Android Compose UI/UX Engineering Rules

## Visual Bar & Design Identity

Pocket Agy must feel indistinguishable from flagship native AI apps (**Gemini**, **ChatGPT**, **Claude** for Android) while honoring **Antigravity 2.0's** Project → Session + Overview workflow.

- **Default Theme**: Antigravity Obsidian Dark (`#0D0E11` canvas, `#15171C` elevated surface, `#1C1F26` composer/pill surface, `#262A34` subtle 1dp hairlines, crisp off-white `#F1F3F6` primary text, muted `#9BA3B0` secondary text, refined blue-violet streaming accent `#7C9BFF`).
- **Additional Theme Modes**: Pure OLED Black (`#000000` canvas), System Light/Dark, and optional Material You dynamic accent (Android 12+).
- **Typography**: Clean editorial hierarchy with generous reading line-height (`1.5x` body), crisp monospace code blocks with horizontal scroll and 1-tap Copy button, tabular numerals for timestamps and quota percentages.

## Layout & Interaction Craft

1. **Edge-to-Edge First**: Always call `enableEdgeToEdge()`, handle `statusBarsPadding()`, `navigationBarsPadding()`, and smooth `imePadding()` / `imeNestedScroll()` so the floating composer tracks keyboard elevation with zero jank.
2. **Left Navigation Drawer (Antigravity 2.0 Sidebar Adaptation)**:
   - Edge-swipeable `ModalNavigationDrawer` mirroring Antigravity 2.0 Desktop: Search bar, prominent `+ New Conversation` pill, collapsible **Projects → Sessions** containers, pulsing active indicator for `RUN_STATE_RUNNING`, relative timestamps (`2h`, `2d`), inline `Show N More` expansion, long-press bottom sheet (Pin, Star, Rename, Archive, Delete), compact **5h / Weekly Quota** bars, and `Settings` footer.
3. **Editorial Chat Canvas**:
   - Assistant replies render full-width (no cramped chat bubbles) with smooth streaming cadence; user prompts render in clean right-aligned pill containers.
   - Collapsible **Thought Process** accordion, compact tappable **Tool Execution** pills, and rich **Artifact Preview Cards** that open a dedicated Markdown/Code reader.
   - Maintain smart auto-scroll: stay pinned to bottom while streaming only if the user hasn't scrolled up; show a floating scroll-to-bottom FAB immediately when scrolled away.
4. **Floating Pill Composer**:
   - Single-row expanding to max 5 lines, with `+` attach (Photo/File), `/` slash command sheet, `@` mention picker, compact Model/Effort chip, Voice dictation mic button, and animated Send / Stop action button.
5. **One-Handed Overview Bottom Sheet (Desktop Side Pane Adaptation)**:
   - Opens via top-right Overview icon showing **Artifacts**, **Modified Files**, **Subagents / Background Tasks**, and **Session Engine Capabilities**.
6. **Haptics & Performance**:
   - Subtle `HapticFeedbackType` feedback on message send, tool approval, long-press menus, and stream completion.
   - Use stable `key`s and `contentType`s on every `LazyColumn` item; keep state immutable and unidirectional (MVI / UDF with `StateFlow`); target zero dropped frames at 60/120fps.
