# CB-MOD10 — Advanced mod organization and reviewed bulk operations

Base: CB-MOD09 `fb9454f337e5a8a39ad2c2cf83c0de5c9aac3d74`.

The Advanced Mods Organize panel offers filtered multi-selection, move into existing visible categories, create child categories, rename within a parent, remove only empty categories, and review the last operation's inverse. No recursive category deletion, overwrite, or move into hidden categories. The full-screen review displays exact folder changes, affected mod count, and a byte witness. Production apply requires explicit confirmation that both game processes are closed and refuses a positive running observation; missing independent process evidence is not proof of idle. The isolated lab remains preview-only.

Bulk enable/disable uses current dependency-checked selection plus the same byte-bound transaction and durable rollback/undo path. Undo rechecks current dependencies for dot toggles, then revalidates the source bytes. An interrupted production operation blocks other Mods changes until explicit stopped-game recovery. Only the last reviewed production operation is retained; edited destination bytes invalidate undo. This is not an Android-wide lock on unrelated file manager/game writes, so keep the game stopped throughout. All local tests use synthetic directories, not live Mods.

Qualification: source-only local checks are distinct from hosted Kotlin compile/JVM and Android instrumentation. Physical game/storage acceptance remains pending. Do not merge until verified.
