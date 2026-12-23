# HubVault Protocol — `hubvault/1` and `hubvault-folder/1`

This document is the exact wire format HubVault stores in a GitHub repository. The
implementation in `:core` is authoritative; this file describes what it writes and
what it strictly validates when reading.

## 1. Repository layout

All HubVault data lives under a configurable **prefix** (default `hubvault`, validated
as one or more relative segments of `[A-Za-z0-9._-]`, with no `.`/`..` segments). All
paths are derived from validated UUIDs; names and paths from downloaded JSON are never
concatenated into repository paths.

```
<prefix>/.hubvault                                  bootstrap marker (see §6)
<prefix>/folders/<folderId>.json                    folder marker (folderId = UUID)
<prefix>/files/<fileId>/manifest.json               file manifest (fileId = UUID)
<prefix>/files/<fileId>/chunks/000000.bin           chunk 0 (6-digit, zero padded)
<prefix>/files/<fileId>/chunks/000001.bin           chunk 1 ...
```

- `fileId` and `folderId` are random UUID v4 values rendered canonically in lowercase
  (`8-4-4-4-12` hex). Parsing is strict: Java's lenient `UUID.fromString` is never used
  directly, and non-canonical strings are rejected.
- Chunk indexes are integers `0..999999`. The chunk file name is the index formatted
  as six decimal digits plus `.bin`. Chunk files and manifests are only ever resolved
  from the validated `fileId` + index, never from strings inside JSON.
- The **root folder is implicit**: there is no marker for root. A folder marker with
  `parentId: null` is a folder directly under root.

## 2. File manifest v1

UTF-8 JSON object. Required and optional fields:

| field | type | notes |
|---|---|---|
| `format` | string | exactly `"hubvault/1"` |
| `id` | string | canonical UUID, must equal the `fileId` in the path |
| `name` | string | 1–500 chars, no NUL/control characters (Unicode allowed) |
| `mime` | string | 1–200 non-control chars |
| `size` | integer | plaintext file size in bytes, `>= 0` |
| `sha256` | string | 64 lowercase hex — SHA-256 of the whole plaintext file |
| `chunkSize` | integer | one of `262144`, `524288`, `1048576`, `2097152`, `4194304` |
| `chunkCount` | integer | `max(1, ceil(size / chunkSize))` (an empty file has one zero-byte chunk) |
| `createdAt` | string | ISO-8601 instant (e.g. `2026-12-23T14:00:00Z`) |
| `chunks` | array | exactly `chunkCount` entries in index order |
| `encryption` | object or null | see below |
| `folderId` | string, **optional** | canonical UUID of the containing folder; omitted/`null` means root |

Each `chunks[i]` is an object with exactly:

| field | type | notes |
|---|---|---|
| `index` | integer | equals `i`, `0..chunkCount-1` |
| `size` | integer | **plaintext** byte length of this chunk; `chunkSize` for all but the last chunk (the last chunk has `size - (chunkCount-1)*chunkSize`, so an empty file's single chunk has size `0`) |
| `sha256` | string | 64 lowercase hex — SHA-256 of the chunk **plaintext** |
| `blob` | string | 40 lowercase hex — Git blob SHA of the stored chunk object |

`encryption` is `null` (plaintext upload) or an object with exactly:

```json
{
  "alg": "AES-256-GCM",
  "kdf": "PBKDF2WithHmacSHA256",
  "iterations": 210000,
  "salt": "<base64 of 16 random bytes, no padding>",
  "noncePrefix": "<base64 of 8 random bytes, no padding>",
  "tagBits": 128
}
```

Example plaintext root manifest (compact, keys may appear in any order in the JSON):

```json
{"format":"hubvault/1","id":"123e4567-e89b-12d3-a456-426614174000",
 "name":"hello.txt","mime":"text/plain","size":5,
 "sha256":"<64 hex>","chunkSize":1048576,"chunkCount":1,
 "createdAt":"2026-12-23T10:00:00Z",
 "chunks":[{"index":0,"size":5,"sha256":"<64 hex>","blob":"<40 hex>"}],
 "encryption":null}
```

A file inside a folder carries the optional `"folderId":"<folder uuid>"` field. Root
manifests omit it, so manifests written before folder support existed decode as root
files without change (`folderId` is allowed but not required when decoding; unknown
fields are rejected).

**Validation:** decoding rejects malformed JSON, missing required fields, unknown
fields, wrong types, non-canonical ids, wrong-size/invalid hashes, unsupported chunk
sizes, inconsistent `chunkCount`, wrong chunk index ordering, wrong chunk sizes
(including a mismatched final chunk), and inconsistent encryption metadata. Invalid
manifests are reported in `LibraryListing.skipped()` / `VaultContents.skipped()` and
are never trusted.

## 3. Folder markers (`hubvault-folder/1`)

UTF-8 JSON object at `<prefix>/folders/<folderId>.json`, with exactly these fields:

| field | type | notes |
|---|---|---|
| `format` | string | exactly `"hubvault-folder/1"` |
| `id` | string | canonical UUID; must equal the path's `<folderId>` |
| `name` | string | trimmed, 1–120 chars, **no `/` or `\`**, no control characters; Unicode allowed |
| `parentId` | string or null | canonical UUID of parent folder, or `null` for root; must not equal `id` |
| `createdAt` | string | ISO-8601 instant |

Folder ids are generated randomly (UUID v4). Names are display metadata only and are
never used to derive paths. When listing, a marker whose `id` does not match its path,
or whose JSON is invalid, is skipped and reported as an invalid entry. A file whose
`folderId` references a missing folder (or a folder with a missing parent) is treated
as living at root by the app so files are never hidden.

**Folder operations** (each is one atomic `tree → commit → ref` update, with conflict
re-parenting retries):

- `createFolder(parentId, name)` — writes a new marker; `parentId` must exist if set.
- `renameFolder(id, name)` — replaces the marker (new name, same id/parent/createdAt).
- `moveFolder(id, newParentId)` — replaces the marker with a new `parentId`; rejects
  moves into itself or any of its descendants (cycle prevention).
- `deleteFolder(id, recursive)` — non-recursive refuses when the folder has any child
  folder or file; recursive deletes the target marker, every descendant marker, and
  every file (manifest + all chunks) in those folders in one atomic commit. Files
  and folders outside the subtree are untouched.
- `moveItem(fileId, folderId)` — rewrites only the manifest with the new `folderId`
  (same fileId, chunks, hashes and encryption metadata) in one commit; target folder
  must exist if set.

## 4. Chunk storage and encryption

Plain chunks are stored as their raw plaintext bytes as Git blobs. Encrypted chunks
store `ciphertext || tag` (GCM tag appended, 16 bytes for `tagBits: 128`), so the stored
blob length is `plaintextSize + 16` — an empty encrypted file stores a 16-byte blob
containing only the tag.

Encryption is AES-256-GCM per chunk:

- **Key:** `PBKDF2WithHmacSHA256(passphrase, salt, 210000, 256 bits)` with the
  per-file random 16-byte `salt` from the manifest. The key is derived once per file
  operation and wiped when done. The passphrase is never stored server-side, logged,
  or included in the manifest or session files.
- **IV (nonce):** 12 bytes = the 8-byte `noncePrefix` followed by the chunk index as
  a 4-byte **big-endian unsigned** integer (`uint32BE`). This is valid because the
  salt/key is unique per file and the prefix is random per file, so `(key, IV)` never
  repeats across files; within a file every chunk has a distinct index.
- **AAD:** UTF-8 bytes of `"hubvault/1:<fileId>:<index>"` (the manifest format, the
  canonical UUID string, a colon, and the decimal chunk index). It binds the
  ciphertext/tag to both the file id and the chunk position.
- **Ciphertext format:** `AES/GCM/NoPadding` output = ciphertext concatenated with the
  16-byte authentication tag. There is no separate tag field.
- GCM output is deterministic for a given `(key, IV, AAD, plaintext)`, which lets a
  resumed upload recompute byte-identical ciphertext for every chunk.

Decryption failures map to a typed `CryptoException` with
`WRONG_PASSPHRASE_OR_TAMPERED` and the message `Wrong passphrase or tampered data: GCM
authentication failed`. The app surfaces this clearly for a wrong/missing passphrase or
for tampered ciphertext/tags. Size mismatches and plaintext SHA-256 mismatches are
`IntegrityException`s with the chunk index and expected/actual values.

## 5. GitHub API usage

All requests go over HTTPS to `https://api.github.com` (`Accept:
application/vnd.github+json`, `X-GitHub-Api-Version: 2022-11-28`, `User-Agent:
HubVault/<version>`, `Authorization: Bearer <token>`). The client never logs headers or
tokens and never puts tokens in URLs. Transport is pure-Java OkHttp 3.14.9.

### Upload

1. Read the source sequentially in `chunkSize` chunks; compute each chunk's plaintext
   SHA-256 and (when encrypting) deterministic ciphertext + GCM tag. Whole-file SHA-256
   is accumulated in the same pass.
2. Create one Git blob per chunk via `POST /repos/{owner}/{repo}/git/blobs` with
   `{"content":"<base64>","encoding":"base64"}`, with bounded concurrency of 2–4
   in-flight chunk uploads (default 3, configurable per upload). Resumed chunks whose
   recorded remote blob still matches the deterministic ciphertext hash are re-used
   instead of re-uploaded.
3. Build the manifest (all chunk blob SHAs known) and create its blob last.
4. Publish **everything in one commit**:
   `POST /git/trees` (`base_tree` = current head commit's tree; tree entries are every
   `chunks/NNNNNN.bin` in index order, followed by `manifest.json` **last**) →
   `POST /git/commits` (parent = current head) → `PATCH /git/refs/heads/<branch>`
   with `force:false`.
5. On a non-fast-forward conflict (HTTP 422/409) the client sleeps with bounded
   exponential backoff (200 ms, 400 ms, … capped at 2 s), re-reads the fresh head and
   its tree, rebuilds the tree on the fresh `base_tree`, creates a new commit parented
   on the fresh head, and retries the ref update (default 5 attempts). Concurrent
   commits by other writers are preserved because their tree entries are the base.
   No `POST /git/refs` is needed because the branch always exists after bootstrap.
6. Manifests are last in the tree update and blob creation happens before a commit, so
   an interrupted upload never produces a partial file in the listing. A failed upload
   leaves only unreferenced blobs (GitHub garbage-collects them); the local session can
   resume it.

Request count for a file of `N` chunks: `N` blob POSTs + 1 manifest blob + 1 tree + 1
commit + 1 ref PATCH (+ retries/conflicts and the extra GETs described in §6).

### Empty repositories

GitHub's Git Data API rejects writes on a repository with no commits with HTTP 409
`Git Repository is empty.` and returns 404 for the canonical empty-tree SHA
`4b825dc642cb6eb9a060e54bf8d69288fbee4904`. Therefore:

- When no ref exists for the branch, HubVault bootstraps the branch with the Contents
  API: `PUT /repos/{owner}/{repo}/contents/<prefix>/.hubvault` with
  `{"message":"HubVault: initialize vault storage","content":"<base64>","branch":"<branch>"}`.
  The small marker content is `{"format":"hubvault/1","kind":"bootstrap"}\n`. This
  creates the first commit/ref; the upload then publishes normally as its child.
- If a head commit's tree is the canonical empty tree SHA, listing treats it as an
  empty tree without calling `GET /git/trees/{sha}` (GitHub 404s for it).
- `POST /git/trees` returns 404 when a deletion set would leave the repository with no
  blobs at all. Single-file delete and recursive folder delete therefore add the
  bootstrap marker to the same commit whenever no other blob would remain; listing
  ignores `.hubvault`.

### Ref read-after-write visibility

GitHub's ref reads can be briefly stale immediately after a ref write. After
`PATCH /git/refs`, `POST /git/refs` and the Contents API bootstrap, the client polls
`GET /git/ref/heads/<branch>` (up to 6 attempts with 100/200/400/800/1600 ms delays,
~3.1 s total) until the written commit is visible, so an immediate list/download sees
the new commit. If the budget expires the write is still considered successful because
GitHub already accepted it.

### Delete

`deleteItem(id)` collects the manifest and every chunk path derived from the validated
`fileId` by scanning the tree, then writes one tree update containing `sha:null`
deletions for the chunks and manifest, a commit, and a fast-forward ref update (with
the same conflict retry loop). `deleteFolder` deletes all chunks and manifests of every
file in the subtree plus all folder markers in one tree update. No path from manifest
or folder JSON is ever used.

### Retries and rate limits

- Network failures and HTTP 5xx are retried up to 4 attempts total with exponential
  backoff (250 ms, 500 ms, 1 s, capped at 8 s).
- HTTP 403 (with rate-limit indicators such as `X-RateLimit-Remaining: 0`, a
  `Retry-After` header, or a rate-limit message) and HTTP 429 are rate limits:
  `Retry-After` (seconds or HTTP-date) wins, otherwise `X-RateLimit-Reset` (epoch
  seconds) is used. If the required wait is ≤ 60 s the client sleeps and retries inside
  the same transfer; if the wait exceeds 60 s the call fails immediately with a typed
  `RateLimit` error that carries the reset epoch so the UI can say when to retry.
- Conflicts (409/422) are never retried by the transport; only the publish/delete
  re-parent loops handle them. 401/403(non-rate-limit)/404 are not retried.
- Typed error hierarchy: `Auth` (401), `Forbidden` (403 non-rate), `NotFound` (404),
  `RateLimit` (403/429 with indicators), `Conflict` (409/422), `Server` (5xx),
  `Network` (transport), `InvalidResponse` (malformed/unexpected payload), `Api`
  (other 4xx), `Cancelled`.

## 6. Resumable upload session (local only, never uploaded)

The app stores a JSON snapshot per transfer in SQLite after session creation and after
every chunk/manifest/publish transition:

```json
{
  "format": "hubvault-upload/1",
  "fileId": "<uuid>", "name": "song.mp3", "mime": "audio/mpeg",
  "size": 12345678, "chunkSize": 1048576, "chunkCount": 12,
  "createdAt": "2026-12-23T14:00:00Z",
  "encrypted": true,
  "salt": "<base64 16B or null>", "noncePrefix": "<base64 8B or null>",
  "keyVerifier": "<64 hex HMAC-SHA256(key, 'hubvault/1:keycheck:<fileId>') or null>",
  "folderId": "<uuid or omitted>",
  "chunks": [{"index":0,"size":1048576,"sha256":"<plain>","storedSha256":"<cipher>","blob":"<git blob sha or null>"}],
  "plaintextSha256": "<64 hex or null>",
  "manifestJson": "<encoded manifest string or null>",
  "manifestBlobSha": "<40 hex or null>",
  "published": false,
  "commitSha": "<40 hex or null>"
}
```

- Chunks with a non-null `blob` are recorded as uploaded. On resume, each recorded
  chunk is recomputed from the source; if its deterministic stored SHA-256 matches the
  record, the remote blob is fetched and hashed to confirm it still exists and matches
  (GitHub may garbage-collect unreferenced blobs). Only then is it skipped. Otherwise
  it is uploaded again; if the source bytes changed for a recorded chunk, resume is
  refused (`INVALID_INPUT`) rather than mixing versions.
- The same `fileId`, `salt` and `noncePrefix` are reused for the whole session, so
  ciphertext and blob SHAs of reused chunks stay byte-identical.
- `keyVerifier` is an HMAC one-way check derived from the file key; it lets resume
  reject a wrong passphrase locally before any network call without storing the key or
  passphrase.
- No passphrase or derived key is ever persisted. The app keeps passphrases in memory
  only for the lifetime of the process and can optionally wrap one globally remembered
  passphrase with an Android Keystore AES-GCM key.
- `published:true` means the commit completed; resuming such a session is a no-op that
  returns the existing item/commit.
- Parsing validates the format, counts, chunk sizes, hashes, partially-uploaded
  invariants (sha/storedSha/blob all present or all absent), encryption parameter
  completeness and UUIDs.

## 7. Verification & integrity rules

- Upload: verifies EOF exactly at the declared size; extra bytes after the declared
  size are an error. Missing bytes fail before publish.
- Download/verify: streams chunks in index order with at most one chunk prefetched
  (two chunk buffers in memory maximum), checks stored length (`plain + 16` when
  encrypted), verifies the GCM tag + AAD, checks each chunk's plaintext SHA-256
  against the manifest, then checks the whole-file SHA-256 in constant time. Any
  failure aborts the destination (deleting/truncating partial SAF output) and throws a
  typed error naming the chunk/index and reason. The manifest itself is fetched fresh
  from the branch head and must decode and match the requested file id.

## 8. Honest limits

- File names, sizes, chunk hashes and folder names in manifests/markers are **not
  encrypted**. Only chunk contents are encrypted.
- There is no signature over manifests. Anyone with push access to the repository can
  delete or replace data; GCM protects encrypted chunk contents against undetected
  modification (wrong key/tamper fails authentication) and SHA-256 catches plaintext
  corruption, but a writer can replace a whole file/manifest consistently. Use a
  private repository and protect your GitHub account.
- A lost passphrase cannot be recovered.
- GitHub repositories have practical size limits and API rate limits (5,000 requests
  per hour for classic tokens). HubVault is not a CDN; see the README music-library
  guidance (soft recommendation: keep a repository around 1 GiB or less).
- Uploaded chunks that are later deleted remain in Git history (unreachable blobs may
  be garbage-collected by GitHub eventually); deleting a manifest hides the file from
  listings but does not erase Git history.
