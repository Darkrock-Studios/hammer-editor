# Sync integration tests

End-to-end sync tests that run the **real client sync engine against a real server**. Each test
spins up an in-process Jetty server ([`RoundTripTestBase`](src/jvmTest/kotlin/com/darkrockstudios/apps/hammer/integration/RoundTripTestBase.kt))
and drives one or more fully-wired clients ([`HeadlessClient`](src/jvmTest/kotlin/com/darkrockstudios/apps/hammer/integration/HeadlessClient.kt))
through it. Unlike the server-side `:server` e2e tests, which drive the HTTP API by hand, these
exercise the client's store / hash / conflict logic — the layer where divergence bugs actually live.

## The model-free oracle

The hard part of testing sync is knowing the expected end state. We mostly avoid computing it, and
instead assert two properties that any correct sync must satisfy — both on `RoundTripTestBase`:

- **`assertConverged(projectName, vararg clients)`** — every client holds exactly the entity set the
  server holds, hash for hash, and the same property bag on every note. Doesn't care *what* the entities
  are, only that the sides agree.
- **`assertResyncSilent(client)`** — an immediate extra sync moves nothing over the wire. Built on
  **`tapWire()`**, an `HttpSend` interceptor that records real traffic (`download_entity` 200 vs 304,
  `upload_entity`). Any client/server hash divergence surfaces here as a re-download or re-upload.

`tapWire()` is the workhorse: assert what actually crossed the wire, not what the client claims it
did. The null-timestamp re-download bug was a `200` where a `304` belonged.

## The three regimes

Sync output is a function of `(client baseline, client ops, server ops)`. New tests should slot into
one of these:

| Regime | Setup | Oracle |
|---|---|---|
| **First-time** | client empty, server has entities | every entity pulled; client converges to server |
| **No-change** | nothing changed since last sync | `assertResyncSilent` — zero wire transfer |
| **Mixed** | creates / edits / deletes on one or both sides | `assertConverged` + `assertResyncSilent`; conflicts only where both sides touched the same entity |

## Coverage map

**First-time**
- `ServerDownloadsEntityTest` — server-only scene lands on a clean client
- `TwoDeviceSyncTest` (`a second device downloads…`) — a second device adopts an existing project

**No-change**
- `ResyncStabilityMatrixTest` — every entity type × edge-case field values, server-originated, resync silent
- `UploadResyncStabilityMatrixTest` — same matrix for client-created entities
- `ResyncDownloadsNothingTest` — all types in one project; first sync pulls + heals, second is silent
- `SyncHashStabilityTest`, `EditResyncNoConflictTest`, `ResyncBaselineScenariosTest`, `EntityTypeResyncMatrixTest`, `SyncedHashBackfillTest` — targeted baseline / hash-agreement cases

**Mixed**
- `MixedSyncFuzzTest` — seeded property test: random create/edit/delete/rename across all types, converge + silent
- `TwoDeviceSyncTest` (`independent edits…`) — two devices, disjoint edits, converge
- `IndependentEditsTest`, `ClientDeletionTest`, `ClientUploadsEntityTest`, `ServerOriginatedEntitiesTest` — specific transitions
- `ConflictPickClientTest`, `ConflictPickServerTest` — the conflict sub-case (both sides touch one entity)
- `ImageReIdRewritesReferencesTest`: a re-IDed image takes the references to it along; deleting a used image removes it from the text on every device
- `ReIdRefreshesCachesTest`: the saved statistics and reference index follow a re-IDed chapter, scene or entry, even if the sync is cancelled or a recount runs partway
- `EntryReIdTest`: a re-IDed entry survives whether the server holds, deleted or never used its old id
- `InterruptedReIdTest`: a scene re-IDed by a cancelled sync isn't overwritten when another device takes its new id
- `RetryAfterFailedUploadTest`: a retry doesn't duplicate what the failed sync uploaded, and another device doesn't upload over it
- `EntryImageUpgradeTest`: a migrated entry image uploads without conflict, with or without another device repairing the entry's server hash first
- `NoteBagSyncScenariosTest`: a note's property bag and the list of boards between two devices, with an older app or server on the other side, and past the probe
- `RestoreBackupSyncTest`: a restored backup conflicts with the server's newer copy, except for its board layout, which wins on every device while cards added since stay
- `ProjectCoverSyncTest`: a cover follows its image to another device and is cleared when the image is deleted
- `SyncFuzzTest` — single-entity edit/rename fuzz (legacy; `MixedSyncFuzzTest` is the broader net)
- `CoAuthoringSyncTest`: two accounts on one project: invite, edits, conflicts, park and resume, leave, owner delete, stats by author

## Adding tests

- **A new scenario**: extend `RoundTripTestBase`, drive `HeadlessClient`s, and finish with
  `assertConverged` / `assertResyncSilent` rather than hand-rolled state checks.
- **Two devices on one project**: `secondDeviceFor(primary, localName)`. The primary must have synced
  once. A second device that creates entities after adopting should re-open its editor
  (`initializeSceneEditor()`) first, mirroring a real session re-deriving its next id.
- **Two accounts**: extend `CoAuthoringTestBase`. Each account's device is its own install
  (`newDevice`); `on(device) { ... }` restarts the client as that install, closing every open client.
  Membership goes through the server's `ProjectMemberRepository`.
- **More fuzz coverage**: add seeds to `MixedSyncFuzzTest.SEEDS` (a failure prints the seed + iteration
  to replay).
- **Scripted "other device" changes**: `seedServerEntity` / `mutateServerEntity` /
  `seedServerEntityDeletion` (+ bump `last_id`) set server state directly — more faithful than a second
  real client for server-originated changes, since it sidesteps shared client-side id allocation.
