# Sign-in foundation (V129): persons, invitations, recovery, sessions, two-step policy

**Status: built and tested by agents; Gate-15 human security review is still required before customers.** Nothing
here has been reviewed by a person. Treat every statement below as a claim to verify, not a sign-off.

Plan items: MB-2a (persons and memberships), MB-2b (invitations, e-mail verification, password recovery), MB-2c
(sessions), MB-2g (two-step policy). Not in this slot: MB-2d/2e (workspace domains, host cookies), MB-2f (POS devices
and cashier switch), MB-2h (custom domains). Migration `V129__persons_sign_in.sql`; tests
`platform.SignInFoundationTest` and `platform.DatabaseSessionsTest`; API in `docs/api/API.md` ("V129 sign-in") and
`.openapi/openapi.json`.

## Model

| Table | Class | What it holds |
| --- | --- | --- |
| `persons` | platform | The human: e-mail (unique, case-insensitive), name, password hash, sealed TOTP secret, verified flag, last workspace |
| `users` | tenant | A person's **membership** of one workspace (`person_id`, unique per workspace): role, home company, active, session version |
| `person_recovery_codes` | platform | SHA-256 of the person's two-step recovery codes |
| `person_tokens` | platform | Reset and e-mail verification links: SHA-256 only, purpose, expiry, used/revoked |
| `user_invitations` | tenant | Invitations: address, role, home company, SHA-256 of the link, delivery (`EMAIL` or `LINK`) |
| `person_sessions` | platform | The sign-in register: one row per signed-in browser (device, browser, place, workspace, lifetimes, end reason) |
| `http_sessions` | platform | The shared HTTP session store (SHA-256 of the session id, serialized attributes) |

One person can belong to several workspaces with one sign-in. The e-mail is unique on `persons`; `users.email` is now
unique per workspace only and is a copy of the person's.

**Row-level security.** The platform tables hold no workspace rows and are read by key (person id, e-mail, token hash)
by the server code; they are not under RLS, like `tenants` and `platform_operators`. A person's memberships in other
workspaces are never read directly: `person_memberships(person)` (SECURITY DEFINER, V120 pattern) returns only
`(workspace_id, user_id, active)`, and each membership is then read inside its own workspace scope (`Persons`).
`workspace_of_account` (rewritten) and `workspace_of_invitation_token` (new) return workspace ids only. Classified in
`docs/database/TABLE_CLASSES.md`; listed in `docs/security/RLS.md`.

## Backfill and merge rule

Every existing `users` row gets a person. Rows with the same e-mail (case-insensitive) across workspaces merge into
**one** person; the credentials of the merged person come from the row chosen by, in order:

1. two-step sign-in turned on, first;
2. the latest `last_login_at`;
3. the latest `password_changed_at`;
4. the earliest `created_at`;
5. the smallest id.

The other rows keep their membership but now sign in with the winner's password and authenticator. Two rows of the
**same** workspace that differ only by case stop the migration with an error; an operator resolves them first.
Recovery codes move to the person when they belong to the winning row.

## Expand and contract

This slot is the **expand** step. Credentials are authoritative on `persons`; the old columns stay, kept in step, so
code that still reads them keeps working (`ClientAdmins`, `OperatorQuery`, `ProvisioningService`, `DemoAccounts`, the
V42 claim trigger).

Deprecated, to be dropped in a later contract slot:

- `users.password_hash`, `users.must_change_password`, `users.password_changed_at`
- `users.mfa_secret`, `users.mfa_enabled_at`, `users.mfa_last_step`
- the table `mfa_recovery_codes`

How they stay in step:

- `Persons.sync(person)` copies the person's credentials into every membership, each inside its own workspace scope,
  after any write to `persons`.
- The trigger `users_mirror_credentials` copies a legacy write on `users` to the person. It only takes a column that
  differs both from the old row and from the person, so `Persons.sync` does not echo back.
- The trigger `users_mirror_email` moves the person's address when `users.email` is written (the V-none rename of
  the demo client's sample sign-ins to `@choiceofcollection.demo` does this). The new address is unconfirmed and open
  links sent to the old one are revoked. It is refused when the person also belongs to another workspace.
- The trigger `user_person` creates the person for a new `users` row. If the address already has a person, it refuses
  with "invite it to the workspace instead". A row inserted with `person_id` copies the person's credentials.

The contract step has three parts:

1. Switch the remaining readers to `persons`.
2. Drop the columns above, `mfa_recovery_codes`, the mirror triggers and `Persons.sync`.
3. Make `users.email` a view or a join.

## Flows

**Sign in.** The form posts the address and password, plus the browser's time zone for the device list. The server
finds the person and checks the password hash. It then picks the membership:

1. the person's last workspace, if it is active and the membership is active;
2. otherwise the oldest active membership in an active workspace.

The session id changes at sign-in (`changeSessionId`). A register row is written with method `PASSWORD`, `DEMO` or
`INVITATION`. The two-step code step, the forced password change and the two-step setup gate work as before. They now
read the person.

**Switch workspace.** `POST /api/auth/workspace` works only for another active membership of the same person; anything
else answers 404. The session id changes, the register row moves to the new membership, and the person's last
workspace is remembered. Security event `WORKSPACE_SWITCHED`. The web shows a switcher in the top bar and the profile
menu when the person has more than one workspace. It sits beside the V121 company switcher, which changes the company
inside one workspace.

**Invitation.** An ADMIN invites an address with a role and a home company. The link carries 256 random bits in the
URL fragment; only its SHA-256 is stored. It works once and expires after 7 days. An earlier open invitation of the
same address is revoked. The link is e-mailed through `AccountMail` (the Test inbox in development).

When it cannot be e-mailed (no `app.public-url`, or no e-mail provider), the administrator receives the link **once** in
the answer and hands it over. It is never stored in the idempotency record.

Accepting with a new address: choose a name and password. The person and the membership are created and the browser
is signed in. An e-mailed link also confirms the address.

Accepting with an address that already has a sign-in: the browser must be fully signed in as that person (password
and, when due, the two-step code); otherwise the answer is 409 `SIGN_IN_REQUIRED`. The invitation page offers the
sign-in inline. The membership is then added and the session moves to it.

A token only ever names one invitation in one workspace. Unusable links (unknown, used, revoked, expired) all give
the same 400 `LINK_INVALID` and count against the client address. Audit: `USER_INVITED`, `USER_INVITATION_REVOKED`,
`USER_INVITATION_ACCEPTED`; security events `INVITATION_ACCEPTED` and `INVITATION_FAILED`.

**Forgot password.** `POST /api/auth/password-reset/request` always answers 202 with the same body, after the same
minimum time (`app.security.recovery.response-floor`, 400 ms by default). That holds whether or not the address
exists, is malformed, or is rate-limited.

- At most 3 links per person per hour; a new link revokes the earlier ones.
- The link is valid for 30 minutes, stored as SHA-256, and goes to the person's address through the workspace of their
  last or oldest active membership.

Using the link:

- sets the password;
- confirms the address;
- bumps the session version of every membership;
- ends every registered session of the person (`PASSWORD_RESET`);
- revokes their other links and open activation links.

A refused password leaves the link usable. Events: `PASSWORD_RESET_REQUESTED`, `PASSWORD_RESET_SUCCEEDED` and
`PASSWORD_RESET_FAILED`, plus the audit `PASSWORD_CHANGED`.

**E-mail verification.** A signed-in person can ask for a link: 24 hours, at most 3 an hour. The page confirms only
when the person presses the button, so a mail scanner that opens links does not confirm. Event `EMAIL_VERIFIED`.

**Password change.** The change revokes every other session of the person, in every workspace (`PASSWORD_CHANGED`).
The current session is saved again under the new session version.

**Administrator actions.**

- *Reset password* and *Reset two-step sign-in* write the person. They are refused (409) when the person also belongs
  to another workspace: one workspace's administrator cannot take over a sign-in used elsewhere, and the person uses
  Forgot password instead.
- *Sign out everywhere* (`POST /api/admin/users/{id}/revoke-sessions`) ends that membership's sessions in this
  workspace only. Audit `USER_SESSIONS_REVOKED`.
- Deactivating a user ends their sessions there.

## Sessions

- **Shared store.** `DatabaseSessions` is a custom Tomcat session manager, with no new dependency.
  - Every API instance reads and writes `http_sessions`, so two instances share sessions.
  - Rows are keyed by the SHA-256 of the session id, so the cookie value is never stored.
  - Attributes are serialized and read back through an allow-list of classes.
  - A row is written only when its contents changed. The last-access time is written at most every 30 s.
  - Invalidation, expiry and the old id after `changeSessionId` delete the row.
  - The session cap counts rows across instances.
  - `app.security.sessions.store=memory` keeps the single-instance store.
- **Lifetimes.** Both are enforced by the server on every request through `person_sessions`, independently of the
  cookie: idle 30 minutes (`app.security.sessions.idle-timeout`) and absolute 12 hours
  (`app.security.sessions.absolute-timeout`). An ended session is invalidated and answers 401.
- **Device list.** Profile menu, then Signed-in devices. Each entry shows the device, browser, place (from the
  browser's time zone), workspace, how it signed in, and when it signed in and was last active. Each can be signed out
  on its own, or all but this one together.
- **Cookies.** Unchanged: `HttpOnly`, `SameSite=Strict` and `Secure` (except in the local demo profile). CSRF is
  unchanged: the double-submit token is held in the session, which the shared store carries between instances
  (`DatabaseSessionsTest`).
- **Session fixation.** A new session id at sign-in, at workspace switch, at invitation acceptance and at the password
  change.
- **POS, offline till and edge.** Unchanged. The till signs in like any user. The V123 offline unlock is checked on the
  device. The V126 edge keeps its own `edge_sessions` cache of cloud session hashes. `PosOfflineTest`,
  `ShopServerTest` and `EdgeGatewayTest` pass.

## Two-step policy (MB-2g)

`MfaPolicy` makes two-step sign-in mandatory for workspace administrators when `app.mfa.required-for-admins` is true:
the default in `application.yml` (`MFA_REQUIRED_FOR_ADMINS`). The demo profile and the tests set it to false; a test
turns it on (`SignInFoundationTest`, `MfaTest`). A demo workspace is exempt either way. Platform operators always use
two-step sign-in (V42, not configurable).

When it is required:

- a password sign-in without an authenticator is held at the setup screen (`MFA_SETUP_REQUIRED`) until it is enrolled;
- the authenticator cannot be turned off while any membership of the person requires it.

There is one authenticator per person for all workspaces. The secret is sealed (AES-GCM), bound to the person or, when
backfilled, to the V17 user id. The 10 recovery codes are stored as SHA-256 and each works once.

The demo owner and the demo personas sign in without two-step in the demo profile.

## Threat model

| Threat | Mitigation |
| --- | --- |
| Stolen database rows reveal tokens or sessions | Only SHA-256 of links, recovery codes and session ids is stored; passwords are bcrypt; TOTP secrets are sealed |
| Guessing link tokens | 256-bit random tokens. Each failure counts against the client address (`ActivationRateLimit`, `ActivationAttemptLimit`). Lookups are by hash, so timing does not reveal a valid token. TOTP codes are compared with `MessageDigest.isEqual` |
| Account enumeration | Reset requests answer the same body after the same floor. Invitation and link failures answer one shape. Sign-in keeps its generic message |
| Mail-bombing through reset or verify | 3 links per person per hour, plus the per-address request limit |
| Token in logs or `Referer` | Tokens travel in the URL fragment; pages remove the fragment before any request |
| Host-header poisoning of links | Links are built from `app.public-url` (must be `https://`, or `http://localhost` in development), never the request |
| An invitation adds the wrong person or workspace | The token names one invitation in one workspace. An existing person must be fully signed in as the invited address |
| A workspace admin takes over a shared sign-in | Admin password and two-step resets are refused for a person with another membership |
| Session hijack lasts forever | Server-side idle and absolute limits; revocation from the device list, by an admin, on password change or reset |
| Session fixation | `changeSessionId` at sign-in, workspace switch, invitation acceptance and password change |
| Cross-workspace reads | Memberships come only from `person_memberships`. Each workspace is read in its own scope (RLS, `FailClosedTest`, `RowLevelSecurityTest`) |
| Deserialization through the session store | Attribute classes are read through an allow-list (`DatabaseSessions.ALLOWED_CLASSES`) |

Known limits for the reviewer:

- `persons` is not under RLS. An SQL injection in server code could read it, as it could `tenants` today.
- The device "place" comes from the browser's time zone, which the browser reports itself. It is a hint, not a
  location.
- The `CONTINUED` register method marks sessions that existed before V129 (and test sessions); they get the same
  lifetimes from first sight.
- The demo profile still runs as the embedded superuser (V120 note), so RLS is bypassed there.
- `persons.last_workspace_id`, `person_tokens.workspace_id` and `person_sessions.workspace_id` have no foreign key to
  `tenants`. Its key-share lock would make every sign-in wait behind the workspace write lock (`Store`,
  `SELECT ... FROM tenants FOR UPDATE`). Workspaces are never deleted.

## Operator fallback (replaces the MB-0g interim hand-over where e-mail works)

New team members are now invited by e-mail, and anyone who forgot a password resets it themselves.

The hand-over remains for three cases:

- **Invitations without e-mail.** When `app.public-url` or an e-mail provider is missing, the inviting administrator
  receives the link once and passes it on through a separate channel.
- **First administrator of a new workspace.** The operator's activation link (V97, `/activate`) is still handed over
  by the operator. E-mailing it with `AccountMail.activation` is the next step, not done in this slot.
- **A workspace administrator's temporary password.** It still exists for a single-workspace person who cannot receive
  e-mail. Forgot password is the default.

## Configuration

| Property | Default | Notes |
| --- | --- | --- |
| `app.public-url` (`APP_PUBLIC_URL`) | empty: links are handed over | Base of every e-mailed link; demo `http://localhost:5173` |
| `app.security.sessions.store` (`SESSION_STORE`) | `database` | `memory` for one instance |
| `app.security.sessions.idle-timeout` / `absolute-timeout` | `30m` / `12h` | Enforced server-side |
| `app.security.recovery.response-floor` | `400ms` | The minimum answer time of a reset request |
| `app.mfa.required-for-admins` (`MFA_REQUIRED_FOR_ADMINS`) | true in production, false in demo and tests | MB-2g |

## Hooks for later slots

- MB-2d/2e workspace domains: `Persons.signInPrincipal` is the one place that picks the workspace at sign-in, and
  `WorkspaceSwitch` the one place that changes it.
- MB-2f POS devices and cashier switch: `person_sessions.method` and `SignInSessions.begin` take a new method.
- MB-2h custom domains: links use `PersonLinks.absolute`, which builds on `app.public-url`.
