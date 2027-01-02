# CB-MOD26 — Exact-file bulk updates

- Batch selection uses one unambiguous candidate per installed identity and one
  listing/file ID per selected update. Upgrades dispatch through the existing
  download journal, review queue and bounded review capacity. Partial dispatch
  reports admitted, already active and remaining entries; it does not imply
  completion or retry an unresolved job.
- Queue entries bind the exact storage identity as well as the installed version
  and logical destination. Exact replacement review uses the fresh physical
  path, including category nesting, dot-disabled folders and legacy
  `.disabled` leaf names. The existing transactional archive engine preserves
  configuration, snapshots and clean/merge behavior; no automatic enabling or
  flattening occurs.
- Only the successful app-owned archive transaction can write an exact-file
  completion receipt (selection, archive SHA-256, root binding and destination).
  Merely observing the target version does not advance the queue. A receipt
  proves a historical transaction, not publisher authenticity or immutable
  current asset bytes. A process interruption between filesystem commit and
  receipt persistence is deliberately unverified, never automatically retried.
- Legacy plans may still approve an already downloaded archive against a fresh
  reviewed root; unscoped legacy dispatch must be replanned.
- Incoming bundle members cannot silently satisfy another selected exact file.
  The CB-MOD27 audit checks active optional minimums, required transitive
  dependencies and cycles. SMAPI loader declarations remain excluded.
- New JVM policy and Android fixture cases cover legacy disabled paths, optional
  compatibility, bundle conflicts and durable receipt/root mismatch behavior.
  Hosted Android and physical-device qualification are separate.
