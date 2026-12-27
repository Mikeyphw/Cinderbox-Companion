# CB-USF05 — Native batch installation policies

Every native archive still requires explicit review and approval. A registered
USF04 batch has a durable local default: Ask (initial), merge files, or atomic
clean replacement. Set the default on any review to affect subsequent items,
including jobs not admitted yet. This is not an automatic installation switch.

- For any archive, inherit the default or select Ask, Merge, or Clean.
- For multiple installed manifests in one archive, choose individual modes
  (up to 128 overrides); individual choices take precedence. Ask requires a
  concrete replacement choice for every installed manifest.
- Optionally choose an existing organizational category for new mods, for
  this archive or the remaining batch. Blank means Mods root. Updates never
  move existing mods, including disabled/nested mods.
- Merge retains old files missing from the archive; clean replaces the old
  folder. Both retain the existing root config.json and use recoverable
  CB-MOD07 staging, snapshots and rollback. No direct destructive deletion
  before staging. A multi-mod ZIP remains one transaction.

Preferences are app-private, versioned, atomic records scoped to a committed
ordered batch. Membership matches the exact run job UUID and Nexus mod:file
pair, not just a mod ID. Archive choices also bind to SHA-256; per-manifest
choices bind to normalized UniqueID within that archive. Non-batch downloads
keep their existing review UX. Invalid records, stale approvals, unsafe
categories, conflicts and invalid merge shapes refuse installation; adjust
the choice and re-review. Corrupt run records fail closed rather than
silently treating a potentially registered job as unrelated.

No new localhost route or browser authority is added. The browser only
supplies exact fresh download authorization as in USF04. Each installation
revalidates policy revision, receipt, destination fingerprint and archive
bytes. Local policy edits persist across app process restarts but do not
change other batches. An already registered identical ordered manifest is
the same batch identity, including on resume.

Host policy tests: scripts/devtool/usf02/UserscriptInstallPolicyStoreTest.java.
Android mixed-mode nested transaction coverage:
Usf05MixedReplacementTest. Android and physical qualification required.
