# CB-SMAPI06–07 — dual runtime native activation

Two upstream source lines are supported by the same contract: 4.5.2.5 retains
its Harmony callback and audio loader; 4.5.2.6 retains its host integration.
Code lives in Mikeyphw/SMAPI-For-Cinderbox compat/4.5.2.5 and compat/4.5.2.6.
Do not cross-install runtimes by semantic version.

## Admission
Root module native-catalog.tsv maps an exact installed host APK SHA-256 to
one qualified source version/commit, fork release tag, archive SHA-256,
core DLL basename and SHA-256. Duplicate or absent host records refuse
native launch. Catalog starts with no admitted records because neither
Android build has been physically qualified. The existing bind APK pin
and legacy root actions remain separate. No additional secrets.

Companion Native Play reads that root-owned catalog through the fixed
native_status action. If the exact core isn't installed, it retrieves the
exact pinned tag from Mikeyphw/SMAPI-For-Cinderbox, verifies GitHub metadata,
archive size and digest, and validates the staged DLL hash before promotion.
The app uses the existing bounded ZIP transaction with the root operation
lock held across staging and promotion; refuses running Cinderbox, verifies
the core before retaining the prior version in a unique sibling backup.
If the post-promotion check refuses, the old runtime is restored. Neither
the launcher APK nor mod objects are replaced. The user must not start
Cinderbox externally during an install. Native Play will not use a partial
legacy install transaction. No automatic APK modification or re-signing.

## Profile use
Choose root storage, enable Native SMAPI in Root settings, select profile and
Play. Once a qualified catalog entry exists, Play installs/updates if needed,
runs the existing verified incremental generation staging, checks the exact
runtime again, then atomically publishes the generation as the app-private
smapi-mods-path.txt. It opens Cinderbox normally. No namespace entry, bind,
mount race or Ready wait inside Cinderbox. The native marker persists after
exit and across process restarts. Ordinary icon launches reuse the most
recently **published** profile; changing metadata alone is not publication.
Neither profile generations nor mod slots are deleted. The root script refuses
unknown marker ownership, labels or generation identities.

Close Cinderbox before selecting another profile for publication. Explicit
Clear native profile removes only the verified marker; toggling native off or
root storage off clears before committing that choice. Bind activation refuses
while a native marker is present. Native failure never silently falls back to
bind. If root is unavailable, use existing root recovery when access returns;
clearing app data also removes its private library and is NOT a recovery step.
The stock SMAPI downloader refuses while native mode is selected.

Qualification still required: exact Android host build/reference provenance,
full runtime ZIP, actual launcher loading the external core and real private
symlinks, full mod and content pack gameplay, and backup/recovery on device.
Host tests exercise the real source path selection but are not handset proof.
A new catalog record requires reviewed artifact hashes and evidence, then a
module update; Companion itself does not need version-specific code changes.

## CB-SMAPI08–11 hosted candidate handoff

The compatibility branches now build candidates in the fork's Android release
workflow, using the existing private reference token and pinned upstream stock
ZIP and Android dependency archives. Only the core DLL is replaced after hosted
identity, ABI and ZIP parity checks. Candidate asset names use
`smapi-internal-<version>-cb-<source12>.zip`; release tags use
`cb-native-<version>-<source12>`. The current Companion asset pattern and
exact qualified-tag lookup already support this format. Candidates are
prereleases and remain inadmissible until physical review. No catalog record
is automatically added by hosted CI. The schema test accepts future valid
reviewed records rather than requiring the catalog to remain empty forever;
both supported versions are exercised independently by the host fixture.

After physical qualification, compare the released receipt and ZIP digest,
APK SHA-256, core basename/digest and source commit with the evidence. Add
only the reviewed seven-field row to the root-owned catalog in a normal PR.
The production app will then retrieve that precise candidate on Native Play;
no bind activation or version-specific app update is necessary.
