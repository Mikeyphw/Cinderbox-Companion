# CB-SC01 — Console bridge compatibility and diagnostics

Based on merged PR #126. Scope: compatibility diagnosis only, not physical
qualification, command execution receipts, log selection (SC02), transport
replacement or automatic mod installation. The existing authenticated Binder
provider and normal SMAPI RawCommandQueue are retained.

## Runtime and protocol

- Bundled bridge 1.1.0 probes the exact SCore singleton, RawCommandQueue type
  and Add(string): void delegate; a mismatch or tick-hook failure fails closed.
  CommandManager.GetAll is an independent optional capability. A missing,
  invalid or failing catalog cannot stop a compatible native command queue.
- Additive poll_v1 extension: bridge.version, bridge.smapiAssembly,
  bridge.queue, bridge.catalog. The version and SMAPI **assembly** version
  are bounded numeric identifiers; they are not claims of supported game
  versions. Legacy peers without the extension retain v1 functionality.
  A present invalid or unsupported queue diagnostic cannot claim readiness.
- Compatible queue and fresh game tick are separate checks. An unavailable
  catalog clears stale suggestions but permits manual entry when ready.
  Incompatible runtimes can still report their status over a reachable Binder
  provider. No additional exported method, permission, listener or caller
  identity bypass; no change to single outstanding request/no replay.
- Cached successful managed-Android reflection, not cached initialization
  exceptions. Fixed log diagnostics are emitted only when transport status
  changes. No raw exception messages or raw command arguments in bridge
  diagnostic lines. A failed Binder transport cannot report via that same
  transport, so inspect the game's SMAPI log; no inferred cause in the UI.
- Full console and overlay share readiness and compatibility information.
  Legacy bridge installations can be updated through the existing reviewed
  archive queue. No automatic replacement or profile state change.

## On-device diagnostic codes

Find `CB_CONSOLE_BRIDGE` in the actual SMAPI log after starting Cinderbox
with bridge 1.1.0 installed and enabled in the active profile.

| Observation | Action |
| --- | --- |
| `queue=ready` | Exact native queue resolved; verify fresh ticks and actual output. |
| `core_missing`, `singleton_unavailable`, `queue_missing`, `queue_signature_mismatch`, `queue_probe_failed` | Inspect the actual SMAPI build and its native queue API. Commands remain unavailable. |
| `tick_hook_failed` | Inspect game-loop API compatibility. |
| `catalog=unavailable` | Suggestions unavailable; manual commands can still work when ready. |
| `transport=reachable` | Binder call and reply succeeded; does not mean commands are enabled or executed. |
| `android_runtime_unavailable`, `android_api_mismatch`, `android_context_unavailable` | Managed Android runtime/API/context could not be resolved; temporary initialization is retried. |
| `binder_access_denied` | Check actual Cinderbox UID/package/provider visibility; do not weaken caller checks. |
| `provider_unavailable_or_rejected` | Verify Companion installed for the same user, provider availability/visibility and actual request; this code cannot distinguish these cases conclusively. |
| `binder_unavailable`, `binder_call_failed`, `empty_provider_reply`, `protocol_mismatch` | Check provider lifecycle and installed versions; no network fallback is automatically enabled. |

## Verification

Host source contracts, pure C# reflection/transport-classification fixtures
(run by the existing bridge packager), and Android JVM broker regressions
cover missing queue, independent catalog, invalid diagnostics and disconnect
state. Android instrumentation and real Cinderbox runtime are still required.
Compile references alone cannot establish managed Android Binder availability.
Console/bridge path changes trigger the existing reusable canonical debug build via the device-lab workflow.
No release qualification or physical-device success is claimed.
