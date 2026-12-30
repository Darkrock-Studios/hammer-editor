# Synchronization Protocol

This doc will try to give a brief (_as possible_) overview of the client/server synchronization
protocol Hammer
uses.

## Two levels of syncing

**Account Sync:** This synchronizes what projects the Account has, its own and those other accounts
share with it (see [Project membership](#project-membership)), creating, deleting, renaming or
moving the project directories on the client, and the group directories they are nested in (see
[Project groups phase](#project-groups-phase)). It also carries the account-level **Story Ideas**
phase (see [Story Ideas Sync](#story-ideas-sync-account-level)).

**Project Sync:** This synchronizes an individual project and all of its Entities

---

## Account Sync Protocol

Before any project level syncing is done, we must first do an Account level sync.

This will handle creating, deleting, and renaming projects, to bring the client and server into
parity with each other.
Every local project already has a `projectId`, minted by the client when the project was created
(see [Persisted data tiers](ARCHITECTURE.md#persisted-data-tiers)). Account sync creates each local
project the server does not know under that same `projectId`, which is then the key to syncing the
project with the server.

### Phase ordering

The phases run **delete, then rename, then create**, and the order is load-bearing. A project name is
unique per account server-side, so until the delete has freed the name of a project the same session
is about to delete, a rename onto it is rejected and a creation under it adopts the doomed project.
Renaming a project onto a name another live project still holds answers `409 Conflict`.

### Project IDs

A project's `projectId` belongs to the client: it is minted locally when the project is created and
sent with the create request, and the server stores the project under it. Account sync classifies
each local ID against the `begin_sync` response:

- **Listed in `projects`:** the server has the project; nothing to create.
- **Listed in `deletedProjects`:** the ID is tombstoned. A tombstone records a real server-side
  delete and is permanent: the server refuses to create that ID again, and the delete phase removes
  the local project. It never removes a shared project's folder (one whose `project.toml` has an
  `ownerId`), and it keeps a project with sync off under a fresh ID (see
  [Per-project sync switch](#per-project-sync-switch)).
- **In neither:** the server has never seen the ID. The project is new, or it last synced against a
  different server (or one whose database has since been reset). The client creates it on the
  server under the same ID. A shared project is never created: it is parked instead (see
  [Shared projects on the client](#shared-projects-on-the-client)).

The classification uses the raw `begin_sync` response. A project the client has queued for
deletion is filtered out of the working copy of that list, but it is still known to the server, and
judging it against the filtered list would recreate what the user just deleted.

The create answers settle which ID the project keeps. Account sync and project sync resolve them the
same way (`ProjectCreateResolver`), except that only account sync, run from the project list, may
change a project's ID (see [Unknown project](#unknown-project-410-gone)). Account sync also leaves a
project that is in use (open in an editor or a background task) as it is: it does not adopt an ID
for it, create it on the server or rename it, and logs that the user should close it and sync
again.

- **Created, or already present under that ID:** the ID stands. The create is idempotent, so
  repeating it after a lost response is safe. That includes a project the account co-authors, which
  answers `alreadyExisted = true` with a null `groupId`.
- **`409` with `project_name_taken`:** another of the account's projects has that name. Account
  sync renames the local project to the first free `name (n)` and creates it under that name; the
  sync log says so. Project sync fails and asks for an account sync. Matching by name happens only on
  the client, before any upload (below), so a name taken here is one this device holds under another
  name: usually a project renamed elsewhere whose rename has not reached this device yet.
  A name still held only because this device's own delete or rename of that project failed this
  session is not sent at all: the create waits for a later sync, once the name is free.
- **Same name, different ID:** servers from before `project_name_taken` answer a name match with
  that project's ID (`alreadyExisted = true`). The client adopts it, clearing the project's sync
  baseline except the entity baselines of a project flagged for a full conflict check (see
  **Dirty Entity**), unless another local project already holds that ID; then the create counts as
  failed and is retried on a later sync.
- **`403` with `not_member`:** another account's project holds the ID and has not been shared with
  this one. The client mints a fresh one and retries once.
- **`409` with `project_id_taken`:** another account created a project under the ID between the
  server's checks and its insert. Handled like `not_member`.
- **`409` with `project_deleted`:** the ID is tombstoned on this account. The client does not retry,
  and logs that the project was deleted elsewhere.

A server project with no local counterpart is created locally under its ID, before any local
project is uploaded. A local project with the same name adopts the server's ID instead, unless it is
already bound to another live server project. So does a directory of that name with no
`project.toml`, which is then treated like a restored backup.

A shared project (the server lists it with an `ownerId`) is never adopted by name and never adopts
an unmarked directory, since either would merge an unrelated local story into the owner's. It is
created locally at the top level with `ownerId` and `ownerName` in its `project.toml`. When a local
folder already holds its name, it is skipped for the session with the name-taken log and arrives
once the user renames their own.

Renames are not queued: a project's name is reconciled against its sync baseline like its placement
(see [Project groups phase](#project-groups-phase)), so a project renamed outside the app syncs too.
Older clients queued renames; the first sync after upgrading turns each queued rename into a baseline
holding the server's current name, which makes the local name win, and drops one whose ID the server
does not list. A rename or move the server refuses, such as with `409` `project_sync_in_progress`,
leaves the baseline as it was, so the next session tries it again.

Queued deletes name a project by ID, so one the server cannot act on is dropped without being sent
rather than retried every session: a **delete** queued against an ID the server does not know is
dropped. The project was deleted before it ever reached the server, and a tombstone for its ID would
only refuse a later create of that ID. A delete answered `409` `project_sync_in_progress`, because
a device or co-author is syncing the project, stays queued and is sent again next session.

Any given user account may only have one sync in progress at a time. Attempting to start a sync when
one is already in progress will result in a failure to begin the sync (`400 Bad Request`).

Account sessions expire after 2 minutes without activity (sliding, refreshed on each use); an
expired session may be reclaimed by anyone. Like Project sync sessions, a live account session may
also be **reclaimed by the same install** that owns it (identified server-side from the bearer
token), so a crashed account sync doesn't lock that device out until expiry. A different install
must wait for the live session to expire.

All account endpoints use `POST` (query params + headers).

```mermaid
sequenceDiagram
	participant Client as Client
	participant Server as Server

	rect rgb(1, 59, 15)
		Client ->> Server: POST /api/projects/{userId}/begin_sync
		activate Server
		Note right of Client: bearer token
		Server -->> Client: 200 OK (Sync Began)
		deactivate Server
		activate Client
		Note left of Server: syncId<br/>projects<br/>deletedProjects
		alt Sync already in progress
			Server -x Client: 400 Bad Request (sync ends here)
		end
	end
	rect rgb(74, 0, 9)
		loop Delete Projects
			Client ->> Server: POST /api/projects/{userId}/delete
			deactivate Client
			activate Server
			Note right of Client: bearer token <br/> syncId <br/> projectId
			Server -->> Client: 200 OK (Delete successful)
			deactivate Server
			activate Client
			alt Delete fails
				Server -->> Client: 4XX Bad Request
			end
		end
	end

	rect rgb(11, 0, 74)
		loop Rename Projects
			Client ->> Server: POST /api/projects/{userId}/rename
			deactivate Client
			activate Server
			Note right of Client: bearer token <br/> syncId <br/> projectId <br/> projectName
			Server -->> Client: 200 OK (Rename successful)
			deactivate Server
			activate Client
			alt Rename fails
				Server -->> Client: 4XX Bad Request
			end
		end
	end

	rect rgb(49, 0, 74)
		loop Create Projects
			Client ->> Server: POST /api/projects/{userId}/create
			deactivate Client
			activate Server
			Note right of Client: bearer token <br/> syncId <br/> projectName, projectId (query params)
			Server -->> Client: 200 OK (projectId, alreadyExisted)
			deactivate Server
			activate Client
			alt Missing parameter or header, malformed projectId, or invalid syncId
				Server -->> Client: 400 Bad Request
			else Invalid project name
				Server -->> Client: 406 Not Acceptable
			else ID held by a project not shared with this account
				Server -->> Client: 403 Forbidden (errorCode not_member)
			else Name taken, ID tombstoned, or ID lost to a concurrent create
				Server -->> Client: 409 Conflict (errorCode project_name_taken, project_deleted or project_id_taken)
			end
		end
	end

	rect rgb(40, 30, 0)
		Note over Client,Server: Story Ideas phase (same session, see Story Ideas Sync below)
	end

	rect rgb(0, 15, 6)
		Client ->> Server: POST /api/projects/{userId}/end_sync
		deactivate Client
		activate Server
		Note right of Client: bearer token <br/> syncId
		Server -x Client: 200 OK (Sync completed)
		deactivate Server
	end

```

The `begin_sync` response also carries `ideasStateHash` (an account-wide hash of the server's
live idea set), which lets the client skip the Story Ideas phase entirely when nothing changed
(see below).

### Project groups phase

Projects can be nested in group directories. Each group has a client-minted `groupId` (stored in its
`group.toml`), a name (the directory name), an optional parent group and an optional description.
A project's placement is the id of the group directly holding it, or none at the top level. Paths are
never sent; they are derived from the parent links on each side.

`begin_sync` carries the server's tree: `groups` (each with `uuid`, `name`, `parentId`,
`description`) and a `groupId` on every entry of `projects`. Both are optional fields, so older
clients ignore them and older servers send none.

The groups phase runs inside the account sync session, in this order:

1. Project deletes (as above).
2. Group creates and updates, parents before children, so a child's parent already exists.
3. Project renames and moves.
4. Project creates, each passing the group it belongs in.
5. Group deletes, after everything has moved out of them.

| Endpoint | Input | Success | Failures |
|---|---|---|---|
| `POST /api/projects/{userId}/group/upsert` | JSON body `ApiGroupDefinition` | `UpsertGroupResponse(groupId, alreadyExisted)` | `400` malformed body or id; `406` invalid name or description over 2000 characters; `409` `group_name_taken`, `group_cycle`, `group_too_deep`, `group_id_taken` |
| `POST /api/projects/{userId}/group/delete` | `?groupId=` | `200` (also for an unknown group) | `400` missing or malformed id; `409` `group_name_taken` |
| `POST /api/projects/{userId}/move` | `?projectId=`, optional `?groupId=` (absent = top level) | `200` | `400` missing or malformed id; `403` `not_owner` (co-author) or `not_member`; `404` unknown project; `409` `project_sync_in_progress` |
| `POST /api/projects/{userId}/create` | adds optional `?groupId=` | `CreateProjectResponse` gains `groupId` | as above |

All of them require the session's `syncId` header, and every id is a UUID. A `syncId` that is not the
account's live session answers `400` with `sync_session_invalid` (see
[Invalid session](#invalid-session-400-sync_session_invalid)).

Server rules:

- **Upsert** creates the group under its client id, or updates the name, parent and description of
  the group already holding that id. An unknown parent places the group at the top level rather than
  failing. Sibling names are unique, ignoring case. A **new** group whose name a sibling already has
  is not created: the server answers with the sibling's id and `alreadyExisted = true`, and the client
  adopts it, as with project names. Renaming or moving an **existing** group onto a sibling's name is
  `group_name_taken`. Moving a group inside itself or a descendant is `group_cycle`. Nesting is capped
  at 8 levels (a top-level group is level 1), counting the whole subtree being moved: `group_too_deep`.
  An id another account holds is `group_id_taken`; the client mints a fresh one and retries once.
- **Delete** moves the group's child groups and projects up to its parent, then removes it. When a
  child group's name collides with a sibling at the parent, nothing changes and the answer is
  `group_name_taken`.
- **Move** and **create** treat an unknown `groupId` as the top level. A create that adopts an
  existing project (same id, or same name) never moves it; the response's `groupId` is where that
  project actually lives, which may differ from the request.

There are no group tombstones. A group deleted on one device disappears from `begin_sync`, and the
client tells "deleted on the server" apart from "created locally" by its sync baseline.

The client keeps a baseline of the last state both sides agreed on, per group (name, parent,
description) and per project (name, placement), in the account `sync.json`. Each attribute is
reconciled three ways:

- Local and server agree: nothing to do.
- No baseline yet: the server wins.
- Only the local side moved off the baseline: push the local value.
- Only the server moved off the baseline: apply the server value locally.
- Both moved: the server wins.

Because the comparison is against the files on disk, a folder renamed or dragged outside the app syncs
like an in-app change. A baseline is only written once an item fully agrees, so anything that failed
or was in use is retried next session.

### Project membership

An owner can share a project with other accounts on the same server, up to five co-authors counting
pending invites. Invites, acceptance and removal happen on the website; the sync protocol only sees
the result. The owner stays `project.user_id`, and each co-author is a `project_member` row.

**Storage is the owner's.** Every project-scoped route resolves the project by its ID alone
(`requireProjectAccess`) and then runs as the owner: entities, entity tombstones, project data and
writing activity are stored under the owner's account and encrypted with the owner's key. A
co-author reads and writes the owner's copy, so every device of every member syncs one copy, the way
an owner's own devices do. The `{userId}` in a URL is still the caller.

**Listing.** The account `begin_sync` lists, after the caller's own projects, every project the
caller co-authors whose owner's account is active. Each carries `ownerId` and `ownerName` (the
owner's pen name, for display only) and a null `groupId`: a shared project sits at the top level of
a co-author's tree, and the owner's placement stays private. Both fields are null for the caller's
own projects. A shared project never appears in a co-author's `deletedProjects` through anything
the owner does.

| Request | Owner | Co-author | Other account | Unknown ID |
|---|---|---|---|---|
| Project routes (`/api/project/…`) | as usual | as usual, on the owner's data | `403` `not_member` | `410 Gone` |
| `create` | as usual | `alreadyExisted = true`, `groupId` null | `403` `not_member` | creates it |
| `rename`, `move` | as usual; `409` `project_sync_in_progress` while any account, the owner included, holds the project session | `403` `not_owner` | `403` `not_member` | `404` |
| `delete` | deletes; `409` `project_sync_in_progress` while any account, the owner included, holds the project session | leave (below) | `403` `not_member` | tombstones the ID for the caller |

`sync_probe` compares a shared project against the owner's rows, and leaves out any project the
caller cannot access. A project whose owner's account is inactive or deleted answers co-authors as
for another account, and is not listed.

**Sessions.** There is one project session per project, whichever account holds it
(`ProjectSyncKey(projectId)`), so a second account asking while it is live gets `409` with
`project_sync_in_progress` and `Retry-After`, like another install of the same account. A co-author's
project `begin_sync` also answers it while the owner's account session is live, since that session can
rename or delete the project. The server checks the caller's and the owner's account sessions again
after claiming the slot, so a delete cannot slip in between. In the other direction, the owner's
`delete`, `rename` and `move` answer `409` with `project_sync_in_progress` while any project session
on the project is live, the owner's own on another device included. The requests within a project session check only that session's
`syncID`: an account session opened meanwhile, by any account, does not stop them.
On the client a busy project `begin_sync` is waited out (see
[Busy project](#busy-project-409-project_sync_in_progress)); any other `409` here fails that project's
sync, and the next sync retries it.

### Leave and delete

A co-author's `delete` is a **leave**: the server removes the membership, ends any project session
the leaver holds on the project, and answers `200`. It writes no tombstone, so the leaver's
`deletedProjects` does not list the project and the owner's copy is untouched.

The owner's `delete` removes the project with its memberships and pending invites, and tombstones
the ID for the owner only. A co-author never finds it under `deletedProjects`: it simply stops being
listed, which parks the co-author's copy.

A `delete` for an ID no project holds still tombstones it for the caller, so a leave that reaches the
server after the owner deleted the project does list the ID in that co-author's `deletedProjects`.
The client keeps the folder anyway (below).

### Shared projects on the client

A shared project's `project.toml` holds `ownerId` and `ownerName`, written when account sync creates
the folder and refreshed for every listed shared project at the start of each session.

- **Never created on the server.** `ProjectCreateResolver` refuses a project with an `ownerId`,
  whatever the server would answer, in account sync and on project sync's `410` path alike: the
  upload would fork the owner's book under this account.
- **Name and placement are the owner's.** `ProjectAttributeReconciler` turns every push of a local
  value into taking the server's for a shared project, so a folder renamed or moved outside the app
  goes back to the server's name and the top level, and nothing is sent. The app's own rename and
  move refuse a shared project.
- **Parked.** A shared project the server stops listing, whatever the cause (the owner removed this
  account, deleted the project or no longer has an active account, or this account left from
  another device), is parked at the start of the session: sync is turned off in its `project.toml`,
  its account baseline is dropped, its folder and project journal are kept, and the change is logged
  once. Project sync parks it the same way on `403 not_member`, or on `410`, under the account
  session lock. Parked is not stored: it is `ownerId` set with `syncEnabled` false, which only
  parking and leaving produce, since a shared project has no sync switch. A parked project is left
  out of every phase like any project with sync off. The journal is kept: it holds the co-author's
  unsynced work and the conflict baselines a rebuilt one lacks.
- **Resumed.** A parked project that is listed again (a re-invite) still has the same ID. Account
  sync turns its sync back on and leaves the journal as it is: its baselines are the last state
  agreed with the server, so the next project sync downloads what the owner's copy gained meanwhile,
  uploads the co-author's parked edits, and conflicts only on an entity both sides changed. It is
  not flagged `verifyAllEntities`, which would conflict on every entity the owner changed. A project
  in use at that moment stays parked until a later session.
- **Never deleted by the server.** The delete phase skips every folder whose `project.toml` has an
  `ownerId`, even when its ID is in `deletedProjects`; parking already covered it. No server state
  removes a co-author's local copy.
- **Leaving.** Deleting a shared project that still syncs leaves it instead: the client turns sync
  off, which parks it, and queues the ID in `projectsToDelete`. The delete phase sends `/delete`,
  which the server treats as a leave. A project with a leave still queued is neither parked nor
  resumed until it is sent. The folder stays, and once parked it can be deleted locally like any
  project with sync off.

### Per-project sync switch

Any local project can be kept off the server from one device with `syncEnabled` in its
`project.toml` (default true). The project's menu on the project list shows the switch for the
account's own projects when a sync server is configured; a shared project has none, as it syncs
while shared and not left. The project is closed there, so its ID can always change. The switch
means "not from this device": other devices and the server are unaffected.

`ProjectsRepository.isSyncEnabled` is the single check. Account sync collects the projects with
sync off at the start of each session (the excluded set, which parked projects join) and every
phase leaves them alone: delete, rename and move in either direction, adoption by name, and create
on either side. They are also kept out of the change probe and project sync (`SyncAccountUseCase`
reports them as `Skipped`), and `ClientProjectSynchronizer` refuses one as a backstop. Edits are
still recorded in the project journal, so turning sync back on resumes with the normal conflict
checks, like a device that has not synced in a while.

- Deleting an excluded project locally does not delete it on the server. The delete dialog offers
  *Also delete on the server* when the project has an account sync baseline; otherwise, if the
  server still holds it, the next account sync creates it locally again.
- When the server lists an excluded project's ID under `deletedProjects`, the delete phase keeps the
  folder and records the ID in the account `deletedProjects`. Account sync never re-mints it.
- Turning sync on for a project whose ID is in the account `deletedProjects` re-mints it first, so
  it uploads as new rather than being refused as `project_deleted`.
  Otherwise the ID is recorded in the account `resumedProjects` until the next completed account
  sync: if that sync finds a tombstone for it, the project is re-minted and uploaded as new rather
  than deleted (an open project is kept with sync off instead).
- A `project.toml` rebuilt because it was lost or corrupt comes up with sync off, under a fresh ID
  and with no owner fields, and the rebuild is logged. Nothing can tell whether the lost file
  belonged to a shared project, so the copy never uploads as this account's own until the user
  turns sync on (see [Persisted data tiers](ARCHITECTURE.md#persisted-data-tiers)).

---

## Pairing another install

Auth tokens are stored per `(userId, installId)`, and a refresh replaces that install's row, so two
devices can never share one token pair. A signed-in device mints a session for another of the
user's devices (the Wear OS app, which cannot type a password comfortably) with:

```
POST /api/account/pair_install/{userId}
  Authorization: Bearer <caller's token>
  form: installId=<the other device's install id>
  201: Token for the new install
```

- The caller's own install is derived from its bearer token, never from the request, and naming it
  is refused with `400`: minting over it would replace the caller's session.
- A blank or missing `installId` is `400`; a pending-deletion or disallowed account is refused the
  same way a token refresh is.
- Any *other* install id is accepted, and because `setToken` upserts on `(userId, installId)` it
  replaces whatever token that install held. Pairing the same watch twice therefore rotates its
  session, and naming a third device's install id signs that device out. Only the account's own
  authenticated caller can do this, and install ids are random UUIDs held on the device itself.
- It shares the login rate limit. The phone never stores a password, so this is the only way it can
  sign a watch in.

---

## Story Ideas Sync (account-level)

Story ideas are account-level content: markdown blobs with tags that live at the projects root
(`.ideas/idea-<uuid>.md`), outside any project. They sync as an extra **phase inside the account
sync session**: same `syncId`, same sliding expiry, no third session type. The full feature
design lives in [STORY-IDEAS.md](STORY-IDEAS.md); this section covers the protocol.

Ideas are keyed by **client-generated UUIDs**, so they don't participate in the Entity Update
Sequence and need none of the re-ID machinery; two devices can create ideas offline with zero
coordination.

### Endpoints

All under `/api/ideas/{userId}/…`, all requiring the account session's `syncId` header (`400` with
`sync_session_invalid` when it is not the account's live session):

| Endpoint | Verb | Purpose |
| --- | --- | --- |
| `/state` | POST | `IdeasSyncStateResponse { ideas: [{id, hash}], deletedIdeas: [id] }` |
| `/idea/{ideaId}` | GET | Download one idea (`SavedIdeaDto { idea, hash }`) |
| `/idea/{ideaId}` | POST | Upload (`IdeaUploadRequest { idea, hash, originalHash? }`) |
| `/idea/{ideaId}/delete` | POST | Delete + write the permanent tombstone |

Upload responses: `200` with the saved copy; `409` + `IdeaConflictDto { server, serverHash }` on a
baseline mismatch; `410 Gone` if the idea is tombstoned (deletion wins: the client deletes its
local copy); `413` over the server's 64 KiB blob cap.

### The phase

1. Fetch `/state`: the server's live `{id, hash}` set plus deletion tombstones.
2. **Tombstones win**: prune local copies of tombstoned ideas and drop their bookkeeping.
3. Push the client's **pending-delete outbox**; each entry is erased on server ack.
4. Reconcile each local idea against the server set:
   - hashes agree → lock the baseline;
   - server-unknown or locally dirty (hash ≠ baseline) → upload with `originalHash = baseline`;
   - local clean but server changed → download the server copy.
5. Download server ideas the client doesn't hold (excluding ones still awaiting our delete).

### Hashing and conflict detection

Per-idea hashing (`IdeaHasher`, in `base` so both sides run byte-identical code) covers every
`StoryIdea` field, following the same evolution rules as `ProjectDataHasher`: presence markers for
nullable fields, zero bytes for the empty tag set, guarded by golden-pin sensitivity tests.

Conflicts mirror project-data sync: the client persists a per-idea **baseline** (the hash last
agreed with the server) in `.ideas/sync.json` and replays it as `originalHash` on upload. A `409`
returns the server copy; the user resolves (either side, or a manual merge in the editable local
pane) and the resolution is re-uploaded with `originalHash = serverHash` from the conflict. An
unresolved conflict simply leaves the idea dirty for next session.

### Deletion propagation

Only the **server** keeps tombstones (`deleted_idea` rows, permanent). The client keeps a
transient `pendingDeletes` outbox in `.ideas/sync.json`, written at delete time and erased on
ack, required because "the server has an idea the client doesn't" is otherwise ambiguous between
*created elsewhere* and *deleted here*. Deletes are only recorded once the install has synced
ideas before (the sidecar's existence is the marker); a never-synced install just deletes the
file. Losing the sidecar degrades to baseline-less uploads and resurrected not-yet-pushed
deletions: annoying but never content loss.

### Skipping the phase (ideas state hash)

The `begin_sync` response carries `ideasStateHash`: an `IdeasStateHasher` hash over the server's
live `{uuid, hash}` pairs (sorted, size-prefixed; tombstones excluded). The client skips the
whole phase when **both** hold:

1. no pending local work: empty outbox, and every local idea hashes exactly to its locked
   baseline (which also rules out local-only or missing ideas), and
2. the hash of those baselines equals the server's `ideasStateHash`.

Tombstones can be excluded safely: a tombstone only matters to a client still holding the idea,
and that client's baseline set necessarily disagrees with the server's live set, forcing the
phase to run. The field is optional: a server that predates ideas omits it and the client runs
the phase unconditionally; any doubt on the client (corrupt sidecar, dirty ideas) also falls
back to running it. Same asymmetric-risk argument as the project probe: a false mismatch costs a
redundant phase, and a "false match" cannot exist while rule 1 holds, because a client never
skips with unsynced local changes.

### Server storage

Same shape-agnostic scheme as entities and project data: the serialized `StoryIdea` JSON is the
wire format, stored verbatim (encrypted at rest with the entity content-encryption path, covered
by key-rotation convergence and the key-prune in-use scan) alongside the client-supplied hash.
The server decodes only to validate shape, so adding a field to `StoryIdea` is a client-only
change.

---

## Pre-Sync Change Probe

Between Account Sync and Project Sync sits an optional optimization. Account Sync brings the *set* of projects into parity; the probe then asks, in a single batched request, *which* of those projects actually have content changes, so the client can skip the per-project sync for every project that has none.

This matters because a full project sync costs ~4 round-trips (`begin_sync`, `project_data`, `writing_activity`, `end_sync`) even when nothing has changed, paid once per project on every app open. The probe collapses that to one request for the whole account.

The probe keeps no required state of its own: a client or server that ignores it loses nothing but speed.

### The Project-Wide Hashes

Each project gets a **project-wide content hash** computed over the two data sources whose divergence is unacceptable:

- all of the project's **entities** (the same per-entity hashes already produced for `ClientEntityState`), and
- the **project-data blob** (author, theme, word-count goal, boards and the rest, hashed via `ProjectDataHasher`).

The aggregate is order-independent of enumeration: sort the entity `{id, hash}` pairs by id, fold `id:hash` pairs plus the project-data hash through the same MurmurHash3 used elsewhere. The function lives in the `base` module (alongside `EntityHasher` / `ProjectDataHasher`) so the **client and server run byte-identical code**.

A second hash, `ProjectContentHasher.hashBags`, covers the notes' [property bags](#note-property-bags), which the entity hashes leave out. It folds the id and bag hash of each note whose bag isn't empty, sorted by id. Boards need no hash of their own: they are part of the project-data blob.

**Writing activity is deliberately excluded.** It is per-device, conflict-free, and the project's authoritative record is the *union* of every device's slot, so no single device ever holds the full set, and a symmetric content hash that included it would never match across devices. It is also explicitly auxiliary (its sync phase already swallows errors and retries next time), so a skipped opportunistic activity sync is consistent with the existing tolerance. The trade-off: a change that touches *only* another device's writing activity will not be detected by the probe, and is picked up on the next sync that runs for any other reason.

### Hash Encoding

Every content hash in this document is MurmurHash3 x64 128 with seed 0. What goes in:

- **Integers, lengths, sizes and markers**: 4 bytes, low byte first. A presence marker is the integer `0` or `1`.
- **Times, and the values in a story date**: 8 bytes, low byte first.
- **Strings**: each UTF-16 code unit as a 4-byte integer. A length counts code units.
- **Image data**: the decoded bytes as they are.

The result is the two 64-bit halves in order, each high byte first, as URL-safe base64 without padding (22 characters).

Strings are ordered by UTF-16 code unit, both for sorting keys and for "the greater value" in a merge.

### Symmetric Comparison

The probe compares **the client's current hashes against the server's current hashes**, not "did the server change since I last synced." A local edit makes the client's hash differ; another device's push makes the server's hash differ; only when both currently agree is the project skipped. One comparison covers both directions, and the server recomputes its hashes on demand from its stored state, with no per-client bookkeeping, in keeping with the protocol's "no required book keeping data" principle.

### Network Protocol

```mermaid
sequenceDiagram
    participant Client
    participant Server

    Note over Client,Server: After Account Sync, before any Project Sync

    Client->>Server: POST /api/projects/{userId}/sync_probe
    activate Server
    Note right of Client: ProjectsSyncProbeRequest<br/>[ { projectId, hash, bagHash } ]
    Note over Server: For each project, recompute the<br/>project-wide hashes and compare
    Server -->> Client: 200 OK
    deactivate Server
    activate Client
    Note left of Server: ProjectsSyncProbeResponse<br/>{ unchangedProjects }

    Note right of Client: Skip unchangedProjects;<br/>sync everything else as normal.
    deactivate Client
```

- `POST /api/projects/{userId}/sync_probe`: read-only, no `syncId` required.
- Request `ProjectsSyncProbeRequest { projects: List<ProjectHashItem> }`, where `ProjectHashItem { projectId, hash, bagHash? }`. A client that doesn't know about property bags sends no `bagHash`, and is compared on `hash` alone.
- Response `ProjectsSyncProbeResponse { unchangedProjects: Set<ProjectId> }`.

The server returns a project in `unchangedProjects` **only** when it is certain it is in sync: the project exists, the caller owns or co-authors it, and every hash the client sent matches the freshly recomputed one (against the owner's rows for a shared project). It omits anything it cannot certify, including any project with an **in-flight sync session** (whose stored hashes may be mid-update). A project the client never sends, or the server never returns, is simply synced the normal way.

If the endpoint is unsupported (older server) or the request fails for any reason, the client silently falls back to a full per-project sync, with no behavior change.

### Correctness

The risk is asymmetric:

- A **false mismatch** (the hashes differ but nothing needed syncing) is harmless: just a redundant full sync.
- A **false match** (skipping a project that was actually divergent) loses no data: skipping is a no-op on both sides, and the next sync still reconciles through the normal dirty/conflict machinery. The only cost is that the two stay divergent longer than they should.

So the one rule the client must uphold is: **never skip a project that has un-synced local changes.** As long as a local change is recorded before a project could be reported unchanged, the probe can only ever *defer* a sync, never hide one; it adds no divergence risk beyond what the existing change tracking already guards.

How the client decides a project is eligible, and how it caches its own project-wide hashes to avoid re-hashing every entity on each open, is a client implementation detail, not part of the wire protocol. Hammer's client doesn't probe a project that has no cached bag hash (the journal of a version that didn't know about bags), a bag change still to be sent, or a [restored backup](#restored-board-layout) still to be synced. It syncs those normally.

---

## Project Sync Protocol

## Goal

The goal of this protocol is to synchronize the various `Entities` on the client to the server.

There is no file history as in a true version control system such as `git`. This is instead a simpler synchronization system, yet still smart enough to detect `conflicts`, and prevent edits on multiple devices from overwriting each other on accident.

As such, there is very little book keeping data, and none of it is actually required. When all actors are fully synchronized, they all contain the full set of data. Thus if the server were to die and lose all of its data, it wouldn't matter. Every client would contain everything necessary to
setup on a new server.

Further more, the protocol is fully fault tolerant. It may fail at any step along the way, and the state of the client and server will remain entirely valid, although not entirely synchronized.

## Network Protocol (overview)

This is largely a client driven synchronization process.

### SyncIDs
The client calls `begin_sync` to get a valid `syncID`. This `syncID` is provided to all subsequent calls, and is terminated with a call to `end_sync`.

There can be only one valid `syncID` per project at any given time, whichever account holds it. This prevents race conditions with two clients syncing the same project at the same time.

#### Reclaiming a session (same install only)

A stale session would otherwise lock a user out of their own project until it expires, for example when a prior sync's `end_sync` never reached the server (the client was cancelled mid-sync, lost auth, or dropped its connection). To avoid this, `begin_sync` may **reclaim** an existing project session, but only when the request comes from the **same install** that owns it.

The install is identified server-side from the authenticated bearer token (never a client-supplied value), so it cannot be spoofed. The rules are:

- **Same install** as the active session → the old session is terminated and a fresh `syncID` is issued. The previous `syncID` immediately becomes invalid.
- **Different install**, session still active → `409 Conflict` with `project_sync_in_progress` and `Retry-After`; the original session keeps its claim, preserving the cross-device race protection above. The client waits and tries again (see [Busy project](#busy-project-409-project_sync_in_progress)).
- **Expired session** (any install) → treated as gone and reclaimable by anyone. Sessions expire
  after 2 minutes without activity (sliding, refreshed each time the `syncID` is used).

The client also fires `end_sync` even when its sync is cancelled, so sessions are normally released cleanly; reclaim is the safety net for the cases where that request can't be delivered.

#### Invalid session (`400`, `sync_session_invalid`)

A request whose `syncID` is not a live session of the right kind answers `400 Bad Request` with
`sync_session_invalid`: the session expired, the server restarted (sessions live in memory), or the
same install began a newer sync that replaced it. This holds for every route that takes a `syncID`:
`upload_entity`, `download_entity`, `delete_entity` and `end_sync` here, the account routes and the
Story Ideas routes. It is not a server fault, and the server logs it at info.

The client ends a project sync at the first entity request answered this way, and an account sync,
Story Ideas phase included, at the first account or ideas request. The sync log says once that the
server no longer has the sync's session and to sync again. What the stopped sync had already settled
is stored and anything still pending stays queued; the client does not retry on its own.

#### Busy project (`409`, `project_sync_in_progress`)

`begin_sync` answers `409 Conflict` with `project_sync_in_progress` and `Retry-After: 5` whenever
something else holds the project: another install or account has its project session, the caller's
own account session is live, or (for a co-author) the owner's account session is live. It is
transient, so the client waits rather than failing:

- The attempt stops before anything is transferred, and the client lets go of the project, so edits
  and other writes on it carry on while it waits.
- The next attempt starts the sync over from the beginning, capturing the local data afresh.
  Reusing what the first attempt read would overwrite anything saved during the wait.
- It waits 5, 5, 10, 15, 15 and 15 seconds between attempts, about a minute, each wait at least the
  server's `Retry-After`. The sync dialog says it is waiting for another device or co-author.
- Still busy after that, the sync fails with a warning. Nothing local is lost: the changes stay
  unsynced and go up on the next sync.
- A sync of new entities only (the Android widget's quick note) doesn't wait; the note goes up with
  the next sync.

#### Unknown project (`410 Gone`)

A project endpoint called with a `projectId` no project holds answers **`410 Gone`**, not `404`.
One that exists but that the caller neither owns nor co-authors answers `403` with `not_member`
(see [Project membership](#project-membership)).
The distinction matters: `download_entity` maps a `404` to "entity deleted on the server" and, for
an entity it doesn't already hold, silently marks it deleted. A project-level `404` would therefore
make a client abandon undownloaded entities when a project vanishes mid-sync.

This is also how a project that has never synced reaches the server: there is no separate
pre-check, `begin_sync` is the probe. Retrying `begin_sync` alone can never succeed, so on
receiving `410` from it the client runs the same create-or-confirm as account sync
(`ProjectCreateResolver`, see [Project IDs](#project-ids)) under its local ID, in an account sync
session of its own. Project sync runs on a project that is in use, so it never changes the
project's ID: if the server answers with a same-name project's ID or `project_id_taken`, nothing
changes locally and the sync fails, telling the user to close the project and sync from the
project list, where account sync adopts or re-mints the ID. Otherwise the client clears the
project's sync baseline, since that described a server project which no longer holds it, and
retries `begin_sync` once. If the create answers `project_deleted`, refuses to adopt an ID another
local project holds, or fails, the sync fails with a log saying so instead. Without this repair the
project would fail every sync, because account sync (above) is not run when syncing a single
project from inside the project itself. A shared project never takes this path: a `410` or a
`403 not_member` parks it (see [Shared projects on the client](#shared-projects-on-the-client)).

You may however have `syncID`s for multiple different projects simultaneously.

These are Project level `syncID`s. Account syncing use separate Account level `syncID`s. There may only be one valid Account level `syncID` at a time, and if there is a valid Account `syncID`, then no Project level `syncID`s are allowed to be created. The Account level sync must finish before any Project level syncs may begin; a Project level session that began first carries on, and the Account level `delete`, `rename` and `move` of its project wait for it (see [Project membership](#project-membership)). Both the caller's own Account level session and, for a co-author, the owner's answer `409` with `project_sync_in_progress` and `Retry-After`, and the client waits (see [Busy project](#busy-project-409-project_sync_in_progress) and [Project membership](#project-membership)).

### Entity Update Sequence
The server will inspect the provided ClientState, and then return a sequence of Entity IDs: every server Entity the client is missing or holds a different version of (compared by hash) and every note whose bag hash was sent and differs from the server's (see [Note property bags](#note-property-bags)), then every id in the ClientState that the server neither stores nor has recorded as deleted. The client uploads those last ones, which may have failed to upload before. It works through the sequence in order, then appends any local Entities the server doesn't know about yet (IDs above the server's `lastId`).

`ProjectEntityRepository.getUpdateSequence` lists Images first, then scenes, drafts, notes, timeline events and encyclopedia entries: every other type can refer to an Image, so a device receives the image before the text that embeds it. Drafts follow the scenes that own them.

### Remote Entity Deletion
The last step before individual Entity synchronization can begin is having the Client notify the server of any locally deleted Entities.

```mermaid
sequenceDiagram
    participant Client
    participant Server

    Client->>Server: POST /api/project/$userId/$projectId/begin_sync
	activate Server
	Note right of Client: body: ClientEntityState (gzip)<br/>per-entity { id, hash, bagHash? }

	Server -->> Client: 200 OK (Sync Began)
	deactivate Server
	activate Client
	Note left of Server: ProjectSynchronizationBegan

    rect rgb(74, 0, 9)
        loop Delete Entities
            Client->>Server: GET /api/project/$userId/$projectId/delete_entity/$id
            deactivate Client
            activate Server
            
            Server -->> Client: 200 OK
            deactivate Server
            activate Client
            Note left of Server: DeleteIdsResponse
        end
    end

    rect rgb(11, 0, 74)
        loop Transfer Entities
        Note right of Client: See breakout section for details
			Client ->> Server: [various]
			Server ->> Client: [various]
        end
    end

    Client->>Server: POST /api/project/$userId/$projectId/end_sync
	deactivate Client
	activate Server
	Note right of Client: X-Sync-Id header<br/>lastSync, lastId (form params)
	Server -->> Client: 200 OK (Sync Terminated)
	deactivate Server
	activate Client
```

## Network Protocol (Entity Transfer)
The Client now attempts to sync each ID provided in the server in the `Entity Update Sequence` in the order provided.

It will now either upload or download each ID depending on what it infers from the combined Client and Server state that has been transferred so far.

### Download
The client has determined that it needs to download the Server's copy of an Entity. This is either because the client is simply missing the Entity, or it has determined that the server has a newer version and it wants to overwrite the local client copy with the server copy.

If the client has a local copy, it sends that copy's hash in the `X-Entity-Hash` header. When it matches the server's copy, the server answers `304 Not Modified` and the client records the Entity as synchronized without transferring the body. It also records that local hash as the Entity's conflict baseline (`EntityTransferOperation.downloadEntry`): the server just confirmed it, and a baseline left stale by a hasher change would otherwise raise a false conflict on the next edit.

For a note the client also sends its bag hash, in `X-Entity-Bag-Hash`. The server then answers `304` only when both match, and otherwise sends the note. A request without that header is compared on the note's hash alone; the client leaves it out when it only asks whether the server's copy is its own upload.

If the server answers `404 Not Found` (an ID in the sequence with no server entity, only possible through server-side data loss or an allocation gap), the client self-heals by whichever side still holds the truth: if it has no local copy either, it records the ID as deleted so it stops appearing in future syncs; if it does hold a copy, it re-uploads it with no conflict baseline to restore the server's. Known deletions are skipped before this point, so the restore can never resurrect an intentionally deleted Entity.
```mermaid
sequenceDiagram
    participant Client
    participant Server

    Client->>Server: GET /api/project/$userId/$projectId/download_entity/$entityId
	activate Server
	Note right of Client: X-Entity-Hash = {local hash, if any}<br/>X-Entity-Bag-Hash = {local bag hash, notes only}

	Server -->> Client: 200 OK (entity body + X-Entity-Type header)
	deactivate Server
	activate Client
	Note left of Server: LoadEntityResponse

	alt Local hashes match server copy
		Server -->> Client: 304 Not Modified (no-op, already in sync)
	end
```

#### Stale Hash Read-Repair (server-side)

The server stores a per-entity hash alongside the entity content. That hash is derived metadata;
the content is the truth. If the hash algorithm or serialized shape changes between when a row was
written and when it's next read (schema evolution, adding fields to entities), the stored hash goes
stale.

The server repairs this itself, lazily, on download: when loading an entity it compares the stored
hash against a hash freshly computed from the content, and on mismatch it rewrites the stored hash
and serves the download normally. The client never sees the repair. Because a stale hash also makes
the entity look changed to the `Entity Update Sequence` check, every stale entity is guaranteed to
be offered for download, so lazy repair converges without any O(n) sweep.

#### Post-Download Enrichment Heal (client-initiated)

The read-repair above is driven by the *server* noticing its own hash is stale. A second,
complementary heal is driven
entirely by the *client*, at the download chokepoint.

If a downloaded entity hashes differently once it's been stored, because storing it backfilled or
normalized a field the
server left null or absent, the local copy no longer matches the server's. Left alone, the server
keeps offering that
entity for download on every sync, so it re-downloads forever.

To break the loop, right after recording a successful download the client re-hashes its stored copy
against the server's
hash. If they differ, it uploads the enriched copy back, using the server's just-recorded hash as
the conflict baseline
(`original hash`). Because the sync session holds the project lock, the server's copy cannot change
between the download
and this upload, and the baseline is exactly what the server holds, so the heal always applies
cleanly, with no conflict
and no `force`.

A value stored for a field the server left null must be one every device derives identically. A
per-device value (a scene's `created` filled from the local project's own creation time, say) heals
the server with a hash the other devices do not share, and each of them then conflicts on the entity
at its next sync. Where no such value exists, the field stays null locally and the heal has nothing
to push; the next real edit stamps it and uploads.

The same heal pushes a note whose merged property bag has more than the server's (see
[Note property bags](#note-property-bags)).

```mermaid
sequenceDiagram
	participant Client
	participant Server
	Client ->> Server: GET /api/project/$userId/$projectId/download_entity/$entityId
	activate Server
	Server -->> Client: 200 OK (server copy)
	deactivate Server
	activate Client
	Note right of Client: Store copy, backfilling lossy fields.<br/>Record server hash as baseline.<br/>Re-hash stored copy.

	alt Stored copy hash != server hash (enriched),<br/>or merged bag != server bag
		Client ->> Server: POST /upload_entity/$entityId
		Note right of Client: X-Original-Hash = server hash (baseline)
		activate Server
		Server -->> Client: 200 OK (server converged)
		deactivate Server
	end
	deactivate Client
```

### Upload
The client has determined that it needs to upload the local Client copy of an Entity. This is either because the server is missing the entity, or the client has a dirty copy that needs to be synchronized.

#### No conflict
In the nominal case, the server will accept the incoming entity, and simply overwrite the Server's own copy with it. The server knows this is safe to do so because it compares the Server copy's hash, with the provided `original hash`. If they match, the Server knows that the Client was editing the same copy which the server will now replace.
```mermaid
sequenceDiagram
    participant Client
    participant Server

    Client->>Server: POST /api/project/$userId/$projectId/upload_entity/$entityId
	activate Server
	Note right of Client: X-Original-Hash = {original hash} <br /> X-Entity-Type <br /> ApiProjectEntity

	Server -->> Client: 200 OK
	deactivate Server
	activate Client
	Note left of Server: SaveEntityResponse
```

#### Conflict detected
In the case where the Server and Client's `original hash` do not match, there is a conflict.

The server infers from this that the client was editing a different version of the Entity than what the server now has. This is probably because a different client uploaded an independent edit of the Entity.

The server will respond with its copy of the Entity and require the Client to resolve the conflict by resubmitting the upload with `force=true` set.
```mermaid
sequenceDiagram
    participant Client
    participant Server

    Client->>Server: POST /api/project/$userId/$projectId/upload_entity/$entityId
	activate Server
	Note right of Client: X-Original-Hash = {original hash} <br /> ApiProjectEntity

	Server -->> Client: 409 Conflict
	deactivate Server
	activate Client
	Note left of Server: ApiProjectEntity

	Note right of Client: {client now helps the user resolve the conflict}
	Client->>Server: POST /api/project/$userId/$projectId/upload_entity/$entityId?force=true
	deactivate Client
	activate Server
	Note right of Client: no X-Original-Hash (force skips the conflict check) <br /> ApiProjectEntity {resolved entity}

	Server -->> Client: 200 OK
	deactivate Server
	activate Client
	Note left of Server: SaveEntityResponse
```
Note that the resolved `ApiProjectEntity` in the `force` request does not have to be exclusively the Client's or Server's copy, it can be a merging between the two that the client helped the user create.

#### Identical content

An upload whose hash equals the hash of the stored Entity is accepted whatever its `original hash`, for every Entity type: two devices that made the same edit don't conflict. A note's bag is still merged.

#### Stale stored hash

The stored hash column can be stale (see [Stale Hash Read-Repair](#stale-hash-read-repair-server-side)), and the conflict check reads the column, not the content. So on a mismatch `ServerEntitySynchronizer.checkForConflict` loads the stored Entity and recomputes its hash; when that equals the client's `original hash`, the client saw exactly this version, the upload is accepted, and storing it rewrites the column. It is also accepted when the recomputed hash equals the uploaded Entity's. Only when the recomputed hash differs from both is it a conflict. This keeps an Entity whose hash algorithm or shape changed (an encyclopedia entry that lost its inline image, for example) from conflicting on its first upload after the change, whether or not a download has repaired the column first.

Uploads carry an `X-Entity-Type` header (the server rejects an upload without one, and answers `409` on a type mismatch, a distinct conflict from the hash conflict above). Before the conflict check, and for `force` uploads too, the type's `ServerEntitySynchronizer.validate` may reject the Entity: `400 Bad Request` for `EntityValidationException`, `413 Payload Too Large` for `EntityTooLargeException` (see [Images](#images)). An upload may also fail with `413` when the encrypted content exceeds the server's row cap, `400` with `sync_session_invalid` when its `syncID` is no live session, or `417 Expectation Failed` for any other non-conflict save failure.

## Images

### Image entities

An Image is a synced Entity holding one picture file: `ApiProjectEntity.Type.IMAGE` (`5`, string id `image`). Other Entities refer to it by Entity id (see [Image references](#image-references)). The wire shape is `ApiProjectEntity.ImageEntity`:

| Field | Content |
|---|---|
| `id` | Entity id |
| `name` | Display name; the client stores the file as `images/<id>~<name>.<ext>`, the name run through `FilenameEncoding` |
| `fileExtension` | One of `ImageFormat.ALLOWED_EXTENSIONS` |
| `base64` | The raw file bytes, URL-safe base64 |

The file travels inline in the upload and download bodies, so a reverse proxy must accept bodies of about 11 MB (see the nginx examples in [HOW-TO-RUN-A-SERVER.md](HOW-TO-RUN-A-SERVER.md)).

`EntityHasher.hashImage` hashes the decoded bytes, not the base64 text: the id, then `name.length` and `name`, then `fileExtension.length` and `fileExtension`, then `bytes.size` and the bytes. The length prefixes keep adjacent fields from bleeding into each other (`"ab"` + `"c"` against `"a"` + `"bc"`).

### Validation

`ImageFormat` (in `base`) holds the rules, so client and server apply the same ones:

- **Extension**: `jpg`, `jpeg`, `png`, `webp` or `svg`, ignoring case.
- **Size**: at most `MAX_IMAGE_BYTES` (8 MiB) decoded.
- **Content**: `sniff` checks the magic bytes for the extension (the PNG signature, `FF D8 FF` for JPEG, `RIFF` then `WEBP` at offset 8). An SVG must have `<svg` as its root element: within the first 1024 bytes, after an optional BOM, XML declarations, comments and a DOCTYPE (internal subset included).
- **Name**: `ImageFormat.isValidName`, which requires a valid `ProjectNameValidator` name that comes back unchanged from `FilenameEncoding.encode` then `decode`. The name is a filename on the client; one that does not round-trip would read back different, hash differently and re-sync forever, so the server refuses it too.

`ServerImageSynchronizer.validate` answers `400` (`EntityValidationException`) for base64 that does not decode, an invalid name, an unsupported extension or content that does not match it, and `413` (`EntityTooLargeException`) over the size cap. `ClientImageSynchronizer.storeEntity` applies the same `ImageFormat.validate` to a download and refuses to store an image that fails it.

### Encyclopedia entry images

`EncyclopediaEntryEntity.images: List<Int>` holds Image ids in display order; the first is the primary image. An entry carries no image bytes. `hashEncyclopediaEntry` appends the list only when it is non-empty: its size, then each id in list order (not sorted, since the order is meaningful). An entry without images keeps its stored hash.

Entry rows stored before images were Entities carry an inline `image` object. Both JSON serializers (`createJsonSerializer`, `createNetworkJsonSerializer`) set `ignoreUnknownKeys`, so those rows still decode and the inline bytes are dropped. Server-side inline images are not converted to Image Entities; only the copies still on a device's disk survive, through the client migration:

- Data version 5 (`Migration4_5`, which calls `EntryImagePromoter`) moves each on-disk entry image to an Image named after its entry and lists it in the entry's `images`.
- When the project has a `sync.json`, the promoter adds the new image ids to `newIds` and each entry that gained one to `dirty`, so the next sync uploads both. For an entry that was clean, it sets the baseline (`syncedHashes[id]`) to the hash of the entry's content before promotion. The server's hash column for that entry may still hold the old hash, which covered the inline image bytes. If this device uploads first, the baseline matches the hash the server recomputes from its stored content (see [Stale stored hash](#stale-stored-hash)). If another device downloaded the entry first, the read-repair already rewrote the column to that same hash. Either order is conflict-free. An entry that was already dirty keeps its baseline.
- `DataMigrator` runs `EntryImagePromoter` again on every launch for projects at data version 5 or later, so an image a failed move left behind is promoted later.

Two devices that migrate the same entry before either syncs each create an Image for it. The entry then conflicts; whichever side the user keeps, the other Image stays in the project, unused.

### Image references

Markdown in scenes, drafts, notes and timeline events embeds an image as a line of its own, `![image](hammer://image/<id>)` (`ImageReferenceSyntax`); entry text offers no way to insert one, but the rewriters still cover any it holds. The alt text carries no meaning, so renaming an image rewrites nothing: Hammer shows the image's current name wherever alt text would be displayed, and the server's web reader passes the alt text through as written. Entries refer through `images`, and project data through `coverImageId`.

A scene image's reference may carry its layout after a `?`: `hammer://image/<id>?w=<1-100>&align=<left|right>`, its width as a percentage of the text and the side of the text it sits against, on a line of its own. The editor, reader mode and the web reader all draw it this way. Each key is written only when it isn't the default (the editor's default width, centred), so an image without a layout keeps the plain reference. A reader ignores a key it doesn't know and a value out of range, taking the default; nothing but letters, digits, `=` and `&` may follow the `?`, and a reference with anything else there names no image. The layout is part of the scene's text and syncs with it. A client that reads references must accept the settings: one that predates them doesn't recognise such a reference as an image. The built-in exporters draw it this way too: PDF, DOCX, RTF and EPUB natively, the Markdown zip as an HTML `img`.

Because references hold Entity ids, a [Re-ID](#terminology) has to rewrite them, and the rewritten referrers have to upload in the same sync.

`EntitySynchronizer.reIdEntity(oldId, newId)` returns the ids of other Entities whose stored content the re-ID rewrote. `ClientImageSynchronizer` renames the file, then runs `ImageReferenceRewriter.remap`; `ClientEncyclopediaSynchronizer` returns the scenes whose entry references `SceneMetadataReferenceRemapper` rewrote. The other types return an empty set.

During `IdConflictResolution`, `IdConflictResolutionOperation` collects these from each `EntityIdChange.rewrittenReferrers` and resolves them through the final old-to-new id map, since a referrer may itself be re-IDed later in the loop. Each one not already dirty joins the dirty list with its synced baseline (`syncedHashes[id]`), and all of them go into `CollatedIds.rewrittenIds`. `EntityTransferOperation` visits `rewrittenIds` as well as the server's `idSequence`, because a referrer the server already holds unchanged is not in the sequence. Otherwise the sync would finish, clear the dirty list, and the next sync would download the server's copy over the rewrite. The cross-type renumbering that runs when a project opens (`DuplicateIdService`) marks the returned referrers dirty the same way.

`ImageReferenceRewriter` covers every holder of a reference:

| Holder | Rewritten | Reported for sync |
|---|---|---|
| Encyclopedia entries | text and `images` | yes |
| Scenes | text, through the loaded buffer when there is one, so an open editor follows | yes |
| Archived scenes | the scene file | yes |
| Unrestored scene edits | unsaved edits an earlier session left on disk | no |
| Drafts | draft content | yes |
| Notes, timeline events | text | yes |
| Project cover | `coverImageId` | no |

Unrestored edits stay local until they are restored and saved; reporting the scene would upload its unchanged file over newer server changes. The cover is project data, written through `ProjectDataRepository.updateData`, which the project data phase uploads (see [Project data fields](#project-data-fields)). Deleting an image runs `ImageReferenceRewriter.removeAll` first, which removes each Markdown reference (the whole line for a block image), takes the id out of `images` and clears the cover. Another device's `ClientImageSynchronizer.deleteEntityLocal` deletes only the file, since the rewritten referrers arrive as Entity updates of their own.

### Web reader

The server's story pages show embedded images. Story prose is rendered with `MarkdownRenderer`'s image policy, which keeps an `img` only when its source is exactly `hammer://image/<id>`, optionally followed by layout settings; any other source is dropped, so prose cannot load an external image. The settings are taken off the source and become a `style` built from known values (a width, and no margin on the side it is aligned to); a `style` the author wrote is never kept. The rendered HTML, cached pages included, keeps those references, and `StoryImageLinks` replaces them with URLs when the page is served:

- A reader's page (`/a/<pen name>/<project>`) links `/a/<pen name>/<project>/image/<id>?s=<signature>`, plus the share's `p` when the page has one. `StoryImageSigner` signs the project id and image id with the token HMAC key, and the image route serves only an id whose signature verifies under any key generation in the keyring, after the same access check as the page. An image is reachable only through a link the server rendered into a page the reader could see, without decrypting scenes on each image request.
- The author's own view (`/story/<project>`) links `/story/<project>/image/<id>`, behind the login, for any image in the project.

Both pages also show the project's cover above the title, linked the same way (a reader's page signs the cover's id like a prose image). The server reads only `coverImageId` from the stored project data and shows no cover when that id names no Image entity it holds, as when the image has not synced yet. The cover's URL is part of the reader page's ETag, so a reader holding the page is not answered `304` once the cover is set or cleared, or its image arrives.

Both routes answer `404` for every failure. The image's stored hash is its weak ETag, so a revalidation is answered `304` without decrypting. Each response carries `Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; sandbox`, so an SVG opened directly cannot run script.

## Note property bags

`NoteEntity.props` is a **property bag**: values kept on a note that aren't its text. It maps an owner (`board` for Hammer's boards) to entries, each a key with a `value` and `at`, the epoch milliseconds of its last change. A removed entry stays with a null `value`, so that the removal can win a merge. Entries are never pruned. The board's keys are `color` and `place:<boardId>`, whose value is `x,y,order`.

```json
"props": {
	"board": {
		"color": { "value": null, "at": 1798502400001 },
		"place:0a1b2c3d": { "value": "-3,4,0", "at": 1798502400000 }
	}
}
```

A client changes only its own owner's entries and keeps owners, keys and values it doesn't know. A bag must not hold Entity ids: a Re-ID wouldn't rewrite them.

### Hashing

The note's own hash doesn't cover the bag. `PropertyBagHasher` hashes it separately: the number of owners, then for each owner in sorted order its name (length and string), its number of entries, and each entry in key order as key, value (presence marker, then length and string) and `at`, encoded as in [Hash Encoding](#hash-encoding). Owners without entries are skipped, so a missing bag and an empty one hash the same: `z6D33dhMdrxYliMWHPUm8Q` (`PropertyBagHasher.EMPTY`).

The bag hash travels beside the note's hash in `begin_sync` and `download_entity`. The probe carries one hash for all the project's bags instead (see [The Project-Wide Hashes](#the-project-wide-hashes)). Each of these fields is optional, and a side that doesn't know it ignores it. The server stores it in the note row's `bag_hash` column, where null reads as an empty bag. A stale one is repaired like the note's own hash (see [Stale Hash Read-Repair](#stale-hash-read-repair-server-side)).

### Missing is not empty

- **`props` null or absent**: the sender doesn't know about bags. The receiver keeps the bag it has.
- **`props` empty**: the sender knows about bags and this note has nothing in its own.

A client or server that knows about bags always sends one for a note, in uploads, downloads and `409` bodies.

### Merging

Bags never conflict. `mergeBags` in `base` takes every entry from both; where both have one, the later `at` wins, and equal times go to the greater `value`, null being the lowest. The result is the same in any order.

- **On upload** the server merges the incoming bag into the stored one, `force` uploads included.
- **On download** the client merges the server's bag into its own. If the note's hash matches the local one, only the bag is written, never the text.

Only copies of the same note are merged: both sides require the same `created` second, which is all the note's hash covers of it. The same id with another `created` is another device's note, and each keeps its own bag.

A client gives a changed entry the later of the current time and its old `at` plus one, so a device with a fast clock can't block later changes. It refuses to grow an owner's section past 16 KB (`MAX_OWNER_BYTES`, UTF-8 keys and values). Merging and storing must not enforce that limit: two bags within it can merge past it, and a side that refused the result would sync forever.

`ServerNoteSynchronizer.validate` refuses a note (`400`) whose bag has an `at` below 0 or after the year 9999, or a control character or half a surrogate pair in an owner or a key: the TOML file of another device could not be read back. A client keeps the `at` it writes within that range. The server never refuses a value for its characters, since a user can paste one and the refusal would repeat on every sync.

### Sending a change

A bag change doesn't mark the note dirty, because that would upload the text against an old baseline and could conflict. The bag hash lists the note in the update sequence instead. The client downloads it, merges, and pushes the note back with the hash it just downloaded as the `original hash` when the merged bag has more than the server's (`healServerIfEnriched`). When the server sent no bag it is one that doesn't know about them, so nothing is pushed: it would drop the bag again on every sync.

The journal's `bagChangedAt` records that a change is pending. It makes the project need a sync and clears the cached project-wide hashes. A full sync clears it, unless a bag changed while the sync ran or the push failed. A failed push doesn't fail the sync.

A note whose text was edited too is uploaded with its bag, and the entries only the server has arrive in the next sync. When a conflict is resolved to the server's note, the entries only this device has go up in the next full sync.

### Mixed versions

| Situation | Result |
|---|---|
| A client without bags edits a note | It uploads no bag; the server keeps the stored one |
| That client is updated later | Its bag hashes differ from the server's, so it downloads the bags |
| A client with bags, a server without | Boards sync, being project data; positions and colors stay on their device until the server is updated |
| A client without boards edits project settings | The boards can go missing on the server until an updated client syncs (see [Boards](#boards)) |

### Restored board layout

When a backup is restored, its board layout wins on every device. Merging alone would undo it, since the server's entries are newer. The restore gives every bag entry and board the time of the restore, unless its own is later, so the backup's positions, colors and board names win and a board deleted since comes back. It then records that time and the ids of the backup's boards, without the deleted ones, in the journal (`restoredBoards`).

While the record is there, the client removes what was added since the backup from the notes the backup had: a color, or a placement on a recorded board, that the note here doesn't have and that was set no later than the restore. The removal is an ordinary bag entry, which other devices merge as usual. The first full sync after a restore marks every note dirty (see [Dirty Entity](#terminology)), and an upload alone would leave those entries on the server, so the client first downloads each note it is about to upload and merges only its bag.

Boards and notes added since the backup are kept, and so is anything changed after the restore, on any device. Times come from each device's own clock, so a change made before the restore on a device whose clock runs ahead can win over it. A backup without boards may be older than boards, so nothing is removed for one. The same goes for a restore that couldn't save the board times, which records no boards. A note that still has a color or a placement on a recorded board from before the restore, since its file couldn't be updated, merges its bag as usual, without removals.

A completed full sync clears the record. A lite, failed or cancelled sync keeps it, and a bag download that failed counts as a failed sync; applying the record again changes nothing. The project isn't probed while it is there. A later restore replaces it. A project without a journal has never synced, so it gets no record.

## Project Data Sync (non-entity blob)

In addition to entity sync, each project has a single per-project blob holding user-authored settings (author name, theme colors, word-count goal, tags, language, spell-check dictionary, book cover, timeline settings, note boards). This blob is synced as its own phase, inserted into the pipeline *before* the entity phases (entity deletion, then entity transfer) so the project's identity is settled before any entity churn.

The blob is a structured object (see `ProjectData` in the `base` module) but is treated as a single unit at the sync layer. Conflict detection is hash-based, mirroring entity sync: the client persists the `lastSyncedHash` it most recently agreed on with the server and replays it on the next upload. It also keeps `lastSyncedSettingsHash`, the hash of the same data without its [boards](#boards).

```mermaid
sequenceDiagram
    participant Client
    participant Server

    Client->>Server: GET /api/project/$userId/$projectId/project_data
    activate Server
    Server -->> Client: 200 ProjectDataDto OR 204 No Content
    deactivate Server

    alt Local clean since last sync, server changed
        Note right of Client: Fast-forward: adopt server state, save lastSyncedHash
    else Both sides changed
        Client->>Server: POST /project_data
        Note right of Client: { data, originalHash = lastSyncedHash }
        activate Server
        alt Hashes match
            Server -->> Client: 200 ProjectDataDto
        else Conflict
            Server -->> Client: 409 ProjectDataConflictDto
            Note right of Client: User resolves per-field
            Client->>Server: POST /project_data
            Note right of Client: { data = resolved, originalHash = serverHash }
            Server -->> Client: 200 ProjectDataDto
        end
        deactivate Server
    end
```

Two further branches aren't diagrammed: if the server has no blob yet (`204`) and the local data is non-default, the client uploads with a null `originalHash` (over an existing blob that is a conflict); and if the hashes already match, the phase is a no-op (re-recording `lastSyncedHash` if it was stale).

Three fields are exempt from the per-field resolver. `boards` merges by id (see [Boards](#boards)). `dictionaryWords` (the project's user spell-check
dictionary) is merged by union on both paths. A word deleted on one device is therefore resurrected if
the other device conflicts before the deletion syncs; that is accepted for a word list.
`deletedTimelines` (tombstones of deleted timelines, kept forever) is also unioned, and a def whose id
is tombstoned is dropped from every merge, so a deletion wins over a concurrent edit of that def. Main
is never tombstoned; a `"main"` tombstone is ignored. When a `409` differs from the local copy only
in these fields, once both sides are merged and tombstoned defs dropped (`differsOutsideAutoMerged`),
the client merges and re-uploads without involving the user. When other fields also differ, the
resolver appears for those and the exempt fields are still merged.
`timelines` is otherwise not exempt: any remaining difference in the list counts as a conflict, and
the per-field choice picks whole definitions by id; fields inside one definition are not merged.
A deletion racing an edit of another field (the theme, say) still asks about that field, because the
`409` carries no common base to tell which side changed it.

Sync writes never clobber a concurrent local edit: the client snapshots the blob when the phase
starts, and when it installs the server-agreed state it re-applies any field the user changed since
that snapshot (dictionary words as an add/remove delta; timeline tombstones unioned; timelines per def
by id, where a local add, change or removal wins, the other defs take the server copy, and a
tombstoned def is dropped; boards merged). Those edits then differ from the recorded
`lastSyncedHash`, so the next sync uploads them.

Unlike writing-activity sync (which swallows errors and continues), a non-conflict failure on the project-data phase fails the whole sync: the data is user-authored and silent loss is unacceptable.

Note: unlike the entity endpoints, the `project_data` and `writing_activity` endpoints are not gated on a `syncID`; they simply run inside the sync session window.

### Project data fields

How each `ProjectData` field feeds `ProjectDataHasher` and how a conflict on it is resolved. Fields
added after the first release contribute zero bytes at their default and open with a negative marker,
so older hashes stay byte-identical and no block can be read as the tail of another. Values are encoded
as in [Hash Encoding](#hash-encoding).

| Field | Hash contribution | On conflict |
|-------|-------------------|-------------|
| `authorName` | presence marker, then the string | per-field pick |
| `theme` | presence marker, then primary and secondary | per-field pick, as a unit |
| `wordCountGoal` | presence marker, then cadence ordinal and count | per-field pick, as a unit |
| `tags` | nothing when empty; else size, then the sorted tags | per-field pick, the whole set |
| `language` | nothing when null; else `-1`, length, string | per-field pick |
| `encyclopediaDictionary` | nothing when `true`; else `-2` | per-field pick |
| `dictionaryWords` | nothing when empty; else `-3`, size, then each sorted word as length and string | union of both sides |
| `coverImageId` | nothing when null; else `-4`, then the id | per-field pick |
| `timelines` | nothing when empty; else `-5`, size, then each def in list order: id and name (length and string), mode code, calendar presence marker (then preset code and optional epoch name and coarsest unit), lane count and each lane | per-field pick, then union by id: the chosen side's defs plus the defs only the other side has, minus any def in `deletedTimelines` |
| `deletedTimelines` | nothing when empty; else `-6`, size, then each sorted id as length and string | union of both sides; never asks the user |
| `boards` | nothing when empty; else `-7`, size, then each board in id order: id (length and string), name (presence marker, then length and string) and `at` | merged by id; never asks the user |

`coverImageId` holds an Image entity id. The client rewrites it like any other image reference: a
re-ID during id resolution remaps it and deleting the image clears it, both through the project data
repository, so the project data phase (which runs after id resolution) uploads the change in the
same sync.

### Boards

`ProjectData.boards` lists the project's note boards: `id`, a short random string that sync never
renumbers, `name`, and `at`, when it last changed. A deleted board stays listed with a null name.
`mergeBoards` merges by id under the same rule as property bag entries, and a board only one side has
is kept, since a missing one is not a deletion.

A client applies that merge whenever it takes settings from the server or uploads its own:

- **Settings unchanged here, boards aside** (`lastSyncedSettingsHash`): it takes the server's settings
  with both sides' boards. If the server lacks some, it uploads the result with the server's hash as
  `originalHash`. Nobody is asked, since this device changed no other setting. A `409` here fails the
  sync and changes nothing locally; the next sync starts from the newer settings. It is rare, as the
  project's sync session keeps other devices from syncing in between.
- **Settings changed here**: the upload includes the boards just read from the server, because a
  settings file an older client rewrote has lost its boards but kept its `lastSyncedHash`. If it gets a
  `409` and only boards changed on the server, the client uploads its settings with the merged boards
  and asks nobody. Any other difference is settled as above, and the result keeps the merged boards.

The server refuses project data (`400`) with a board whose `at` or `id` breaks the rules for a bag's times
and keys (see [Merging](#merging)). A board's name is never refused for its characters.

`lastSyncedSettingsHash` is missing until a client that knows about boards has synced; `lastSyncedHash`
stands in for it. With neither, as after a restore, the baseline is the hash of the default
`ProjectData`. Settings that still have every default take the server's, boards merged. Any others are
uploaded with a null `originalHash`, and the `409` is never put down to boards alone: if they differ
from the server's, the client asks, except over the fields merged automatically.

A client acts on boards alone only when it can reproduce the server row's hash from the data it read.
When it can't, the row may hold a field from a newer client that an upload would erase. If no setting
changed here, it keeps its own boards locally without uploading them. If one did, it asks the user,
unless the two sides differ only in fields merged automatically (dictionary words, timeline deletions,
boards), which it merges and uploads without asking. Either upload loses the newer field.

### Server storage is shape-agnostic

Server storage never depends on client data shape: synced content (entities, project data, and
story ideas alike) is stored as an opaque blob with a **client-supplied** hash. The server never decodes the
blob into the typed model except to *validate* it (`ignoreUnknownKeys`, so fields it doesn't know
still pass); on upload it stores the received JSON verbatim (`hash` field in
the upload request), and on download/conflict it passes the stored bytes back untouched (
`RawProjectData*` DTOs server-side, `JsonElement` data slots). A stored row that no longer decodes
is treated as missing, so the next client upload heals it.

This makes adding a field to a synced model a **client-only** change:

1. Add the field to the model (in `base`) with a serialization default, so old data deserializes.
2. Fold the field into its hasher such that the empty/absent value contributes **zero bytes**:
   existing hashes (stored `lastSyncedHash` baselines, server rows) must stay byte-identical. Hash
   collections in sorted order with a size prefix (see `tags` in `ProjectDataHasher`).
3. Update the hash-sensitivity guard (`EntityHashSensitivityTest` fails automatically until the new
   field provably affects the hash).

The server needs no update, and no protocol bump is required.

**Mixed app versions within one protocol version.** A not-yet-updated client's typed decode strips
fields it doesn't know, so its stored copy of downloaded project data hashes differently from the
server row. To keep that from destroying data, the fast-forward path records `lastSyncedHash` as the
hash of **what it actually stored**, not the server row's hash, so a passive out-of-date device then
just keeps fast-forwarding harmlessly instead of "detecting" a phantom local edit and re-uploading
the stripped copy (which would delete the newer field server-side). The remaining caveat: if the
out-of-date device *genuinely edits* project data during the mixed-version window, its upload
surfaces as a 409 conflict (its baseline no longer matches the server row), and resolving that
conflict uploads its stripped view: the newer field's value is lost (reset to its default) and
propagates that way to the newer device. Accepted as the cost of not forcing lockstep upgrades for
additive changes; genuinely destructive shape changes (removing or re-typing a field) still warrant
a `HAMMER_PROTOCOL_VERSION` bump.

[Boards](#boards) recover from this. A newer client treats missing boards as kept, so its next sync
merges its own back in and uploads them.

## Writing Activity Sync (per-device slots)

After entity transfer, the client syncs **writing activity**, an auxiliary record of writing sessions used for stats and observability (words written, session start/end, sealed flag). Each device tracks its own sessions locally; the project's full activity is the union of every slot, keyed by author and `deviceId`. How a device counts words and whose words the stats show is in [WRITING-ACTIVITY.md](WRITING-ACTIVITY.md).

The model is intentionally conflict-free by construction: **only the owning device ever writes its own slot**. When the client pulls the server's view, it wholesale-overwrites its local copies of *foreign* slots, and merges only its *own* slot before pushing it back. There is no hash-based conflict detection like entity sync or project_data: each device is the sole writer of its slot, so there is nothing to conflict on across devices.

**Authors.** The server stores every slot under the project's owner and stamps each with `authorId` (the uploading account) and `authorName` (its pen name at upload time), ignoring whatever the client sent; GET returns both on every slot. Two accounts signed in on one install share a `deviceId`, so a slot is `(author, deviceId)`: the own slot is the one for this `deviceId` whose author is the signed-in account (or null, before its first round trip). Another account's slot for this `deviceId` is kept as a separate local slot, never merged into the own file, and overwritten wholesale like any other device's. An own file stamped with another account is renamed to that account's synced slot (`{deviceId}.{authorId}.toml`, replacing it) and the signed-in account starts a fresh own log; that account's unsynced sessions there are lost. Two accounts on one install is not a supported setup, only a safe one. The client writes the returned author into its local copy of every slot, so stats work offline. A slot with no author is read as the owner's (`ownerId` for a shared project, the signed-in account for an own one), except this device's own slot, which is the signed-in account's.

For the device's own slot, `mergeOwnSlotSessions` (see [SessionMerge.kt](../common/src/commonMain/kotlin/com/darkrockstudios/apps/hammer/common/data/writingactivity/SessionMerge.kt)) unions sessions by `startedAt`. On collision it keeps the higher `wordsWritten`, the later `endedAt`, and `sealed = local || remote` (sealing is one-way). The local load, merge and save hold the tracker's session lock (`WritingSessionTracker.updateOwnLog`), so words recorded meanwhile are written after it rather than overwritten, and words a failed write left in memory stay there for the next write.

```mermaid
sequenceDiagram
    participant Client
    participant Server

    Client->>Server: GET /api/project/$userId/$projectId/writing_activity
    activate Server
    Server -->> Client: 200 WritingActivityResponse
    deactivate Server
    Note left of Server: [ { deviceId, DeviceLog + author } ]

    Note right of Client: Overwrite local copies of<br/>foreign device slots.<br/>Merge own slot with server's copy.

    Client->>Server: POST /api/project/$userId/$projectId/writing_activity/$deviceId
    activate Server
    Note right of Client: DeviceLog (own slot, merged)
    Server -->> Client: 200 OK
    deactivate Server
```

Endpoints (the project is identified by `projectId` in the path):

- `GET  /api/project/{userId}/{projectId}/writing_activity` → `WritingActivityResponse` (`slots: List<WritingActivitySlot(deviceId, DeviceLog)>`)
- `POST /api/project/{userId}/{projectId}/writing_activity/{deviceId}` body: `DeviceLog`

Locally, the own slot is `{project}/scenes/.activity/{deviceId}.toml` and a synced slot is `{deviceId}.{authorId}.toml`; a pre-author `{deviceId}.toml` of another device is dropped once its authored copy arrives.

Data shapes (`WritingSession`, `DeviceLog`, `WritingActivitySlot`, `WritingActivityResponse`) live in [WritingSession.kt](../base/src/commonMain/kotlin/com/darkrockstudios/apps/hammer/base/http/writingactivity/WritingSession.kt).

Both GET and POST failures are logged and swallowed: the writing-activity phase never fails the surrounding project sync. Activity data is auxiliary observability; a transient network or server error must not block the user's actual content from syncing. Local state is left untouched on a failed GET, so the next sync simply tries again.

## Client Operations Sequence
Beyond the network side of the Protocol, the Client is doing a bit of work to ensure data loss is not possible, and to work out what should be done with the minimal book keeping data it has.

```mermaid
flowchart TD
    A[PrepareForSync] --> B[FetchLocalData]
    B --> C[FetchServerData]
    C --> D[CollateIds]
    D --> E[Backup]
    E --> F[IdConflictResolution]
    F --> P[ProjectDataSync]
    P --> G[EntityDelete]
    G --> H[EntityTransfer]
    H --> W[WritingActivitySync]
    W --> I[FinalizeSync]
```

`IdConflictResolution` re-IDs each id in `newIds` at or below the server's `lastId`, unless the server's copy is this device's own upload from a sync that then failed. That `lastId` is the highest of the one the last finished sync saved, the stored Entity ids and the deleted ids, so it covers what a failed sync uploaded. Only a successful sync clears `newIds`, so the id alone can't tell whose upload it is. The client calls `download_entity` with the id's `syncedHashes` hash or, if there is none (the upload's response may have been lost), the local Entity's hash:

- `304`, or a copy whose hash is the local Entity's (a later upload's response may have been lost): the Entity keeps its id and stays in `newIds`, so this sync uploads any later edits. The matched hash becomes its conflict baseline.
- Any other copy or `404`: the Entity is re-IDed. A different copy might be a newer version of the upload or another device's Entity uploaded over it, so both are kept, even if that leaves a duplicate.
- A `500` with `entity_unreadable` (the server can't decrypt or decode its copy): the Entity is re-IDed, so the rest of the sync can go ahead. Unless the unreadable Entity is a Scene, which the server leaves out of the sequence, a full sync still ends as failed, because it can't download that copy.
- Any other error: the sync fails. Every id is checked before the first re-ID, so nothing has moved.

An Entity that would keep its id is still re-IDed if it refers to a re-IDed one, directly or through others (`referencedIds`). Keeping it would upload it pointing at the re-IDed Entity: a Scene would leave a folder that another device renamed. A matching hash doesn't prove such an Entity is this device's either. Two devices can each place their own Scene on the timeline under the same ids, and the placements hash the same.

A `404` is the exception: with nothing on the server to be taken from, an uploaded Entity that refers to the re-IDed one keeps its id and uploads again with the new reference. A new id would leave its first upload behind as a duplicate.

An id with neither hash, or in the server's `deletedIds`, is re-IDed without asking. Ids above `lastId` aren't checked: the server holds nothing under them. At or below it, another device would re-ID its own Entity instead of uploading over the server's copy, and the project's sync session stops other devices changing the server's copy before this sync uploads.

Before the first re-ID, the `syncedHashes` of every Entity to be re-IDed are dropped. If the sync stops partway, a retry then compares the rest by their current content, so it can't keep one that now points at a re-IDed Entity.

`IdConflictResolution` updates the journal around each re-ID, without waiting for the sync to succeed: it adds the new id to `newIds` before the Entity moves, then marks the referrers dirty (a scene's drafts and everything inside a group are marked before the move) and moves the old id's record to the new one. An interrupted sync then still uploads the Entity as new, or re-IDs it again if another device has taken that id, instead of downloading over it.

A re-ID touches several files: a Scene's drafts, metadata, unsaved text and timeline placements all hold its id. So it is journaled in `pendingReIds` before anything moves, and cleared once everything has. If the app stops in between, the next open or sync of the project finishes the move to the same new id and marks everything that refers to that id dirty. Until then no new Entity is given it.

A project the server does not hold under its ID, whether it never synced or the server lost it, is
created from inside `FetchServerData`: `begin_sync` answers `410` and the client creates the
project and retries once (see [Unknown project](#unknown-project-410-gone)). Account sync has
normally created it already, so this path is rare.

## Terminology

**Entity**
any individual block of data. Each entity is given a unique ID. Examples include:

- Scene
- Scene Draft
- Timeline Event
- Encyclopedia Entry
- Note
- Image

**Entity ID**
Every Entity is given an Entity ID, which is a unique, monotonically incrementing
integer, with the first valid ID being 1

**Sync ID**
This is a UUID generated by the server and passed back to the client identifying a
particular syncing session to a particular client. The server allows one Account-level session per
account, and one Project-level session per project, at a time to prevent race conditions.

**Entity Update Sequence**
A list of Entity IDs in a particular order determined by the server.
The client will update these IDs in the provided order. The server will leave out IDs of Entities
that do not need synchronization.

**Re-ID**
The process of taking a client side Entity and issuing it a new ID, changing any
references to that ID in the process.

**Conflicts**
The same file that has been edited in different ways on different devices, must allow the user to resolve the conflict in order to bring them back into sync with each other.

**Dirty Entity** When a client edits a local Entity, it adds the **Entity ID** to a "dirty list"
together with that Entity's **conflict baseline**, the hash the server last confirmed for it. At
sync time the client sends this baseline as the upload's `original hash`; if another client edited
the same Entity and synced first, the server's hash no longer matches the baseline and the conflict
is detected.

The baseline is the hash recorded the last time the client and server agreed on the Entity (on a
successful upload or download), **not** a hash re-derived from the current local content at edit
time. Re-deriving it is unsafe: an Entity's hash includes fields such as `lastEdited` that the
autosave can stamp independently of a real content change, so a freshly computed baseline can
disagree with the server even when nothing meaningful changed, forging a phantom conflict. This is
the same locked-baseline scheme `project_data` uses with its `lastSyncedHash`.

A baseline exists for every Entity the client and server have agreed on, set on each successful
transfer. If a baseline is absent the server cannot conflict-check and accepts the upload, so a
project whose sync data predates this scheme backfills a baseline for every in-sync Entity on its
first sync (the local hash, which equals the server's for an agreed Entity) before any upload relies
on it.

A project restored from a backup carries the backup's journal, which describes the server as it was
then: an Entity it lists as clean would download the server's newer copy over the restored one
without a conflict. The restore therefore flags the journal (`verifyAllEntities`), and the next
full sync marks every local Entity dirty against its best known baseline (the confirmed hash, else
the dirty entry's, else the local hash). Every Entity the server changed since the backup then
conflicts; those it did not are left out of the update sequence and the dirty entry is dropped.
Clearing the baselines instead would be wrong here: a null `original hash` lets the restored copy
overwrite the server unchecked. So the flag stays set until that full sync completes, and adopting
another server project's ID before then keeps the baselines: each either matches the adopted
project's hash, which means identical content, or raises a conflict.
A backup from before the project's first sync has no journal; restored over the synced project it
gets an empty flagged one, so every Entity is baselined on its local hash.

The board layout is the exception: the backup's wins (see [Restored board layout](#restored-board-layout)).

The flag covers deletions too. An Entity the server has deleted but a flagged project still holds is
kept: the sync treats it as new and Re-IDs it, since a deleted ID is never used again. Restoring the
same backup again after that sync brings the Entity back a second time, beside the first copy.

**Signed out** A project that has synced keeps journaling while no server is set up, so its new
Entities still get a Re-ID when another device has used, or used and deleted, their IDs. Entities
above the journal's `lastId` that it has no record of are journaled as new before a sync: versions
that recorded nothing while signed out left them behind. Removing or changing the server keeps the
conflict baselines, so an edit made while signed out conflicts with another device's instead of
overwriting it. An Entity that was synced, then deleted on another device, is still deleted.

Those versions could also give an id in the journal's `deletedIds` to a new Entity, which sync then
skips. Data version 7 (`Migration6_7`) adds each one to `pendingReIds` once, so the next open or sync
Re-IDs it. The recorded deletion still applies to the old id.

**Deleted groups** The scenes another device moved out of a group before deleting it only leave it
when the sync finalizes, so deleted groups are removed then, innermost first. One that is still not
empty is left out of `deletedIds`, and the next sync tries again. A deleted group that holds a new
scene is kept as a new Entity.

Finalizing a sync clears the dirty marks of the Entities it uploaded or the server skipped, then
hashes them and re-marks any edited since. The journal is flagged the same way between those two
writes, so a finalize that stops in between leaves the next full sync to find those edits.

A journal that is missing or unreadable is rebuilt from the Entities on disk and flagged the same
way, unless there are none: a fresh device's first sync has nothing to check. It infers no deletions from gaps in the IDs: on a partial copy, a co-author's above all, each
gap would delete an Entity on the server. A gap the server still holds downloads again, so an
Entity whose deletion was lost with the journal comes back once. The journal is written to a temp
file moved over `sync.json`, so a write cut short leaves the previous journal intact. Every change
reads, changes and rewrites the journal under one lock, so two changes can't overwrite each other;
a sync's own writes change only the fields they own, and its final write keeps the ids of Entities
created or deleted locally while it ran in `newIds` and `deletedIds` for the next sync.

**Owner**
The account that created a project on the server (`project.user_id`). The project's storage,
encryption and tombstones are the owner's, and only the owner can rename, move, delete or share it.

**Co-author**
An account the owner invited to a project, which accepted on the website. Its devices sync the
owner's copy; it can leave, but not rename, move or delete the project.

**Member**
An account that may sync a project: its owner or a co-author.

**Shared project**
On a co-author's device, a project whose `project.toml` has an `ownerId`.

**Parked**
A shared project with sync off, because the server stopped listing it or this account left it. Its
folder and journal are kept, and it resumes if it is listed again.
