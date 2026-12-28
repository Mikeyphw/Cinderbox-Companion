# CB-WORK05 — Native Discover Mods workspace expansion

Built on WORK04. Explore, Search, Categories, Collections and Saved have independent
keyed ViewModels; per-tab search and refinements are saved independently. Explore
offers sorting and links to Search; Search waits for a query, Categories waits for
an exact category, and Saved never starts a mod catalog request. Leaving a native
tab cancels pending catalog/category/collection work without clearing completed
results. Saved provides local search and sort, metadata-only inspection without
image requests, and explicit live details. Installed badges remain opt-in; an
empty successful local observation is distinct from an unavailable observation.

Categories loads the Nexus game-scoped category directory on explicit request;
the chosen exact category is sent to the existing full-catalog provider operation.
Exact manual category entry remains available if the directory fails.

Collections uses read-only, bounded and paginated `collectionsV2` metadata,
restricted to Stardew Valley and listed collections with a published revision.
Collection URLs are built from validated slugs. No manifest, exact-file list,
bulk collection deployment or automatic installation is asserted; the official
website is the explicit fallback. Existing individual mod exact-file handoff and
archive review remain unchanged.

Provider references: https://api-docs.nexusmods.com/ and
https://graphql.nexusmods.com/ (collectionsV2, CollectionsSearchFilter).
No authenticated live provider qualification was performed locally. Synthetic
Kotlin query/link tests, Android response parsing fixtures and source contracts
are provided; hosted compilation and runtime qualification remain required.

Next: CB-WORK06 — native Steam & Saves workspace expansion.
