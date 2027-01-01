# CB-SC03–SC09 — Native local chat and command receipts

Bridge 1.2.0, same UniqueID and install location as 1.1.0. Replace the old
mod rather than installing a second copy. Built into the normal Companion APK
and available as a standalone CI artifact. No root, LSPosed, overlay,
Companion pairing, or enabled Companion command toggle is needed for chat.

| Overlay | Implementation |
| --- | --- |
| SC03 | Prefix the exact SMAPI SChatBox.runCommand local path, consume only the smapi namespace. |
| SC04 | Issue unique single-use tickets to RawCommandQueue; resolve through native TryParse and native screen queue. Preserve original registered metadata, callback and exceptions. |
| SC05 | Local-only info messages, bounded synchronous callback output, fixed outcome codes; native log is authoritative. |
| SC06 | Native catalog suggestions via explicit :suggest, names-only in-memory history, :help. No automatic replay or passive keyboard autocomplete. |
| SC07 | Active primary local chat and loaded world only; never hook received messages, never broadcast; reject parsed non-primary screens. |
| SC08 | Preserve authenticated Binder v1 and independent queue/catalog; clear catalog delivery throttle after disconnect; resolve fresh Android resolver after Binder death. |
| SC09 | Correlated fixed-code callback receipts, optional additive wire fields, capability flags and session-aware UI. |

## Ordinary device acceptance (one gameplay session)

1. Install the new normal Companion APK (or standalone bridge ZIP through the
   existing mod installer); replace the existing bridge. Confirm the SMAPI log
   actually loads **1.2.0**, not 1.0.0 or 1.1.0.
2. Start the game and load a save. Look for `CB_CONSOLE_BRIDGE version=1.2.0`
   with queue/chat/execution/output ready. Binder transport may be unavailable;
   this does not affect local chat.
3. Open the in-game chat, type `/smapi help`, then `/smapi :suggest help`,
   `/smapi :history`, and `/smapi cb_nonexistent_command`. Expect queue and
   callback/parse feedback locally. Try an ordinary vanilla slash command too.
4. Enable Companion commands, submit `help` in Companion, and confirm queue
   acceptance changes to callback returned (not a claim of game-state success).
   Disable Companion commands and repeat `/smapi help` in the game.
5. Export the normal SMAPI log; the fixed `CB_CONSOLE_COMMAND` receipts
   distinguish callback_returned, callback_failed, parse_rejected, expiry,
   screen_rejected, tracking_failed and queued_untracked. Preserve the bridge
   version and transport/capability diagnostics.

No raw arguments are included in bridge receipts; native SMAPI and other mods
may log their own command text. Only synchronous messages through the patched
native Monitor.Log are mirrored, not async output or all log levels/sinks.
Mode-specific game chat availability, actual Android Harmony support,
multiplayer isolation and Binder delivery still require device qualification.
If native execution tracking is unavailable, Companion retains original
queue-only behavior while chat refuses untracked execution; the game remains
usable. The known chat path replaces the chat box when the save is loaded,
so chat at title screen is not supported.
