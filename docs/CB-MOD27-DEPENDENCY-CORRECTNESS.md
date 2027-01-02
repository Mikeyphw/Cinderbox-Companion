# CB-MOD27 — Dependency correctness

Rebased CB-MOD25 on master before making these changes. The dependency version
reference is Ekyso/SMAPI-For-Cinderbox commit 2d499a9 (SemanticVersion,
SemanticVersionReader and ModResolver). Companion supports SMAPI's Android
four-part extension, trims versions, uses bounded integer components and
compares the first differing prerelease segment like the runtime. Malformed
versions cannot satisfy a minimum. Build metadata is ignored.

Required dependencies and content-pack hosts participate in transitive
enable/disable cascades. Optional dependencies are not installed or enabled
automatically; if selected, incompatible versions and circular ordering are
checked. The mandatory import-download graph is separate from optional
suggestions. Cycle diagnosis uses iterative strongly connected components;
required dependents inherit failures. SMAPI and Pathoschild.SMAPI declarations
remain excluded from local dependency state (including content-pack host
declarations). No runtime SMAPI-version gating is added.

Profile activation checks the proposed membership, not the outgoing profile.
Missing, ambiguous, incompatible or cyclic selected dependencies block an
explicit profile switch; ordinary active-profile row edits retain independent
successes and report failures. Root profile generation also checks the
selected membership. Existing provider-bound folder witnesses and recovery
journals remain in use. Dependency and import checks are local manifest checks,
not proof of runtime compatibility or SMAPI database overrides.

Regression tests cover version parsing, optional providers, exact cycle members,
transitive blockers, cascade order, and profile activation. Hosted JVM and
physical-device qualification remain required.
