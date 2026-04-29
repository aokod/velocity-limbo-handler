# VelocityLimboHandler

A proxy-side **limbo, queue, and authentication handler** for
[Velocity](https://velocitypowered.com).

This fork is purpose-built for offline-mode Velocity proxies that want to accept
cracked clients (including [EaglerXServer](https://github.com/lax1dude/eaglerxserver))
while still giving premium Minecraft players a FastLogin-style experience - no
backend auth plugins, no impersonation, no per-server setup.

---

## Features

- **FastLogin-style premium detection.** Pre-login consults Mojang for each
  name. Premium names are promoted back to online mode on the fly, while cracked
  names stay in offline mode.
- **Per-route authentication policies.** Each hostname / backend is described
  along two orthogonal axes: a `premium.only` switch that locks the route to
  Mojang-verified players, and a `cracked` block whose `registered` and
  `unregistered` sides each pick their own gate (`limbo` vs `backend`) and
  whether authentication is mandatory. That's expressive enough to cover the
  old `limbo` / `backend` / `disabled` / `premium-only` presets **and** hybrids
  like "registered cracked players log in from limbo, but first-time visitors
  land on the backend and can play immediately". Toggles include
  `enforce-premium`, `premium-name-protection` and `allow-premium-takeover`.
- **Anti-impersonation gamertags.** If an offline-mode connection picks a name
  Mojang owns (or another cracked account already registered), it is rewritten
  to a random Xbox-style gamertag (e.g. `SwiftOtter8142`) before the profile is
  created. They can keep the name on `/register`.
- **In-game auth.** `/register`, `/login`, `/logout`, `/changepassword`,
  `/email`, `/2fa`, `/remember` all run proxy-side. No backend plugins.
- **Password storage.** Argon2id with configurable iterations/memory/parallelism.
- **Optional TOTP 2FA.** Per-account, enabled via `/2fa enable` +
  `/2fa confirm <code>`.
- **Trusted sessions ("remember me").** Configurable TTL bound to a
  `(uuid, ip, eagler-cookie-if-present)` tuple. Opt-in prompt after login by
  default.
- **EaglerXServer soft integration.** If EaglerXServer is installed, trusted
  sessions automatically key on the persistent Eagler cookie for extra safety
  on shared IPs. No hard dependency.
- **Per-hostname routing.** Incoming connections land in limbo, and after auth
  the player is sent to the correct backend based on (in order) explicit
  hostname overrides -> Velocity `forced-hosts` -> last server the player was on
  -> configured default.
- **Queue + reconnect.** The original per-server queue and auto-reconnect on
  backend recovery are retained and layered underneath auth.
- **H2 or MySQL.** Embedded H2 by default, MySQL for multi-proxy deployments.
  Schema is migrated automatically on start.
- **Single jar, shaded dependencies.** HikariCP, H2, MySQL, Argon2, TOTP,
  Caffeine are all relocated so nothing leaks out to other plugins.

---

## Compatibility

- **Proxy:** Velocity 3.4+ (tested against the current SNAPSHOT API)
- **Java:** 21+
- **Limbo server:** any - we develop against
  [PicoLimbo](https://github.com/Quozul/PicoLimbo)
- **MC versions:** 1.8 -> 1.21+ (via ViaVersion as needed)

---

## Quick start

1. Build or download `velocity-limbo-handler-*.jar`.
2. Drop it into your Velocity `plugins/` folder and restart once so the
   `plugins/velocity-limbo-handler/` config folder is created.
3. Edit `config.yml`:
    - `limbo-name` - the name of your PicoLimbo server in `velocity.toml`.
    - `routing.default-server` - where players without a saved location should go.
    - `routing.hostname-overrides` - map hostnames to backend servers (e.g.
      `"play.example.org": "tf"`).
    - `storage.type` - keep `H2` for a single proxy, switch to `MYSQL` for
      multi-proxy setups.
    - `auth-routes.default` - global auth policy. Every named route inherits
      from this one; see "Auth routes" below.
4. In `velocity.toml`, ensure offline-mode is enabled and limbo is the entry
   point:

    ```toml
    online-mode = false

    [servers]
    limbo = "127.0.0.1:25566"
    tf = "..."
    creative = "..."
    try = [ "limbo" ]

    [forced-hosts]
    "play.example.org"  = [ "tf", "limbo" ]
    "build.example.org" = [ "creative", "limbo" ]
    ```

5. Restart the proxy. Schema migrations run automatically; there is nothing to
   install on the backends.

---

## Auth commands

All commands are whitelisted for unauthenticated players while they are in
limbo. Everything else is blocked until they are authenticated.

| Command | Purpose |
| --- | --- |
| `/register <password> [password] [email]` | Create an account. Password is required twice if you want the confirmation prompt; email is optional unless you flip `auth.require-email`. |
| `/login <password> [totp]` | Authenticate. Prompts for TOTP separately if omitted. |
| `/logout` | End the session and invalidate it on this device. |
| `/changepassword <old> <new>` | Change password. Invalidates all trusted sessions. |
| `/email set <address>` / `/email clear` | Manage the account email. |
| `/2fa enable` / `/2fa confirm <code>` / `/2fa disable <code>` | Manage TOTP. |
| `/remember yes` / `/remember no` / `/remember revoke` | Opt in/out of the trusted-session prompt, or revoke all trusted devices. |

Premium (Mojang-verified) players skip `/register` and `/login` entirely.

---

## Auth routes

> **Breaking change in file-version 9:** the `mode` enum is gone. Every route
> is now described along two orthogonal axes (`premium` and `cracked`). The
> `auth-routes` block and inheritance semantics are otherwise unchanged.

Each route is matched against the **hostname** the player connected to (the
authoritative match) or, as a fallback, the **target server name** resolved
from `routing.hostnames`. The first match wins; if nothing matches, the
`default` route is used. Every named route **inherits recursively** from
`default`, so you only need to list the fields you want to override.

### The axis model

Instead of a single `mode`, a route says two things:

1. **Premium side** - `premium.only: true` rejects any non-Mojang-verified
   connection at pre-login. Default is `false`: premium and cracked coexist on
   the route subject to the cracked block.
2. **Cracked side** - a `cracked` block with:
    - `enabled` - master switch. `false` turns the auth subsystem off entirely
      for this route: offline clients pass straight through, nothing is
      persisted, commands are not gated.
    - `registered.gate` / `registered.required` - for players who already have
      a cracked account row. Decide where `/login` runs and whether it is
      mandatory.
    - `unregistered.gate` / `unregistered.required` - for players who don't.
      Decide where `/register` runs and whether it is mandatory.

    Each `gate` is `limbo` (reroute to the limbo server before anything else)
    or `backend` (player lands on their target and is command-gated there).
    `required: false` means the player is marked authenticated at PostLogin
    so commands and gameplay open up immediately; `/login` / `/register`
    stay available as opt-ins.

### Preset equivalences

The four old modes are just points in this space:

| Old mode | New shape |
| --- | --- |
| `limbo` | `cracked.registered.gate=limbo`, `cracked.unregistered.gate=limbo`, both `required=true` |
| `backend` | `cracked.registered.gate=backend`, `cracked.unregistered.gate=backend`, both `required=true` |
| `disabled` | `cracked.enabled=false` |
| `premium-only` | `premium.only=true` |

### Hybrid recipe (the reason v9 exists)

"Registered cracked players must `/login` in limbo (so nobody impersonates
them), but first-time visitors land on the backend and can play immediately -
`/register` is offered but optional."

```yaml
auth-routes:
  default:
    # ...shipped defaults...
  eagler:
    hostnames: ["eagler.example.org"]
    allow-premium-takeover: true
    cracked:
      registered:
        gate: limbo
        required: true
      unregistered:
        gate: backend
        required: false
    username-conflicts:
      # Block cracked impersonation of an existing premium row, but let
      # cracked clients pick up any other Mojang-owned name.
      when-premium-name-seen: { action: deny }
      when-mojang-premium:    { action: allow }
```

### Premium/cracked interaction knobs

`allow-premium-takeover` (default `false`) - destructive. When the real
Mojang owner of a name arrives and a cracked account currently holds that
name in the DB, rewrite the row to the premium UUID and wipe the previous
password, email, TOTP and trusted sessions. Logged as `premium_takeover` in
the audit table.

Everything else about name conflicts is controlled by the
`username-conflicts` block below. The legacy `mojang.enforce-premium` /
`mojang.premium-name-protection` fields still work - when no
`username-conflicts` block is set on a route, the plugin synthesizes an
equivalent rule table from them so existing configs keep their behaviour.

When `enforce-premium` is `true`, Mojang-owned names are always promoted to
an online (Mojang-verified) session at pre-login; the synthesized conflict
table is all `skip` so that behaviour is not duplicated as offline `rename`.
For explicit `username-conflicts` on a route, `rename` / `allow` on a
Mojang-owned name are still overridden the same way while `deny` is honored.

### Username conflicts

Each route independently decides what to do for each of four conflict
conditions. Rules are evaluated top-down; the first non-`skip` action wins.
Omitted rules default to `skip` (move to the next rule); if every rule skips
or misses, the name is admitted unchanged.

| Trigger | Fires when |
| --- | --- |
| `when-registered-cracked` | The submitted name already has a **cracked** row in `accounts`. |
| `when-premium-name-seen`  | Mojang owns the name **and** a **premium** row exists for that name on this proxy. |
| `when-any-name-seen`      | Any row exists for that name (premium or cracked). |
| `when-mojang-premium`     | Mojang owns the name (no DB requirement). |

Each rule accepts one of four actions:

| Action | Effect |
| --- | --- |
| `rename` | At `GameProfileRequestEvent`, rewrite the **offline** profile to a generated Xbox-style gamertag (`SwiftOtter8142`). Used for impersonation-style cases when the name is **not** treated as a Mojang-verified premium session (see `enforce-premium` above). |
| `deny`   | Deny the connection at pre-login with `auth.preLogin.nameConflict`. |
| `allow`  | Admit the name as-is for offline handling. Short-circuits later rules (still overridden for Mojang-owned names when `enforce-premium` is `true`). |
| `skip`   | Default. Move on to the next rule. |

```yaml
auth-routes:
  default:
    username-conflicts:
      when-registered-cracked: { action: skip }
      when-premium-name-seen:  { action: skip }
      when-any-name-seen:      { action: skip }
      when-mojang-premium:     { action: skip }   # with enforce-premium: true, table is all skip
```

Legacy mapping (used when `username-conflicts` is absent):

| Legacy config | Synthesized rule table |
| --- | --- |
| `enforce-premium: true` (the shipped default) | All four rules `skip` (Mojang-owned names → `forceOnlineMode()` in `PreLoginGate`) |
| `enforce-premium: false, premium-name-protection: true` | `when-any-name-seen: deny`, `when-mojang-premium: allow` |
| `enforce-premium: false, premium-name-protection: false` | `when-mojang-premium: allow` |

When `username-conflicts` **is** set on a route, `mojang.enforce-premium` and
`mojang.premium-name-protection` are ignored on that route and the plugin
logs a one-shot INFO line so operators aren't surprised.

### Migration (file-version 8 -> 9)

The only structural change is inside each route: replace `mode:` with a
`premium` / `cracked` pair. Everything under `mojang`, `session`, `argon2`,
`limits` and `require-email` stays the same.

Before (file-version 8):

```yaml
auth-routes:
  default:
    mode: limbo
  eagler:
    hostnames: ["eagler.example.org"]
    mode: backend
    allow-premium-takeover: true
    mojang:
      enforce-premium: false
  guest:
    servers: ["guest"]
    mode: disabled
  premium:
    hostnames: ["premium.example.org"]
    mode: premium-only
```

After (file-version 9):

```yaml
auth-routes:
  default:
    premium:
      only: false
    cracked:
      enabled: true
      registered:
        gate: limbo
        required: true
      unregistered:
        gate: limbo
        required: true
  eagler:
    hostnames: ["eagler.example.org"]
    allow-premium-takeover: true
    cracked:
      registered:
        gate: limbo
        required: true
      unregistered:
        gate: backend
        required: false
    mojang:
      enforce-premium: false
  guest:
    servers: ["guest"]
    cracked:
      enabled: false
  premium:
    hostnames: ["premium.example.org"]
    premium:
      only: true
```

Delete the old `config.yml` (or let BoostedYAML auto-merge) and restart. The
new `default` block is written from the packaged resource if missing.

---

## Storage

- **H2 (default):** single-file database in
  `plugins/velocity-limbo-handler/data/vlh.mv.db`. Good for single-proxy setups.
- **MySQL / MariaDB:** set `storage.type: MYSQL` and fill in host/port/db/user/
  password. HikariCP manages the connection pool.

Migrations live in `src/main/resources/migrations/` and run automatically. Do
not hand-edit rows while the proxy is online.

---

## Trusted sessions

After a successful login the player is prompted with `/remember yes` /
`/remember no`. Opt-ins are stored as a hash over `(account uuid, ip, eagler
cookie if present)` and expire after `session.trust-ttl`. Password changes or
`/remember revoke` wipe them.

If the EaglerXServer Velocity API is on the classpath, the plugin picks up the
Eagler cookie via reflection and includes it in the trust tuple automatically.

---

## Building

```bash
mvn clean verify
```

This produces a shaded jar in `target/`. Tests run against an in-memory H2
database and do not hit the network.

---

## Messages (`messages.yml`)

All player-facing chat and kick reasons are read from `plugins/velocity-limbo-handler/messages.yml` (nested keys, `file-version: 6`).

### `&` codes (default style)

Shipped defaults use legacy Minecraft-style codes before MiniMessage parses the line:

| Input | Effect |
| --- | --- |
| `&0`–`&f` | Standard 16 colors |
| `&k`–`&o` | Obfuscated, bold, strikethrough, underlined, italic |
| `&r` | Reset |
| `&#rrggbb` | Hex color (digits are case-insensitive) |
| `&&` | A literal `&` |

MiniMessage tags (`<red>`, `<click:...>`, gradients, etc.) still work on the same line; `&` translation only rewrites `&`-sequences.

### Silence

Set any message to `""` (or whitespace-only) to **send nothing** for that path. Optional `join.greeting.*` lines ship empty so no greeting is sent until you configure them.

Kick / disconnect reasons that must never be empty use an internal fallback if the YAML value is blank.

### Placeholders

Placeholders look like `<username>`, `<queue_position>`, `<timeout_seconds>`, `<reason>`, `<error>`, etc., depending on the message. The legacy alias **`[queue-position]`** is rewritten to `<queue_position>` for older configs.

### Join greetings

Under `join.greeting.*` you can add one-off lines for scenarios such as premium join, cracked registered/unregistered, premium-name cracked routes, or disabled cracked routes. They fire **in addition to** the normal auth prompts when set to a non-empty string.

For cracked players, the plugin first tries a **gate-specific** message (where auth runs for that player’s registered/unregistered side: `limbo` vs `backend` from the auth route), then falls back to the shared key if the gate-specific line is empty:

| Scenario | Gate-specific keys (try first) | Fallback if both gate lines are empty |
| --- | --- | --- |
| Has account, gate limbo | `crackedRegisteredLimbo` | `crackedRegistered` |
| Has account, gate backend | `crackedRegisteredBackend` | `crackedRegistered` |
| No account, gate limbo | `crackedUnregisteredLimbo` | `crackedUnregistered` |
| No account, gate backend | `crackedUnregisteredBackend` | `crackedUnregistered` |
| Premium-name cracked path | `crackedOnPremiumNameLimbo` / `crackedOnPremiumNameBackend` | `crackedOnPremiumName` |

Placeholders include `<gate>` (`limbo` or `backend`) for use in a single fallback line if you prefer one template.

---

## License

GPL-3.0 - free to use, modify, and redistribute under the same license.
