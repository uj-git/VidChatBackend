# VidChat — Engineering Rules

These are conventions already established and consistently followed in the existing codebase. Follow them for all new code — don't introduce a different style "because it's cleaner," since consistency with the existing ~2000 lines matters more than any individual stylistic preference.

## Architecture — strict layering
```
Controller → Service (interface + impl) → Repository → Entity → DB
```
- Controllers **only** talk in DTOs, never in Entities. Never return an Entity directly from a controller method.
- Services are split into an interface (in `service/`) and an implementation (in `service/impl/`), even for single-implementation services. This is a deliberate choice to demonstrate Dependency Inversion — keep doing it, don't "simplify" by collapsing them.
- Repositories talk only in Entities, never called directly from a Controller.
- Constructor injection only (`private final` fields + `@RequiredArgsConstructor` from Lombok). Never use field-level `@Autowired`.

## Package structure (under `org.uj777`)
```
controller/       — REST controllers
service/          — service interfaces
service/impl/     — service implementations
repository/       — Spring Data JPA repositories
entity/           — @Entity classes
dto/<domain>/     — request/response DTOs, grouped by domain (dto/user/, dto/contact/, etc.)
security/         — JWT utilities, filters, security config
websocket/        — WebSocket handlers, interceptors
config/           — @Configuration classes
exception/        — GlobalExceptionHandler and friends
```
New domains (messages, calls, presence) should follow this same shape — e.g., `entity/Message.java`, `dto/message/SendMessageRequest.java`, not a flat dump into one package.

## Entity / Lombok conventions
- Use `@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder` on entities.
- **Never use `@Data` on a JPA entity.** Its auto-generated `equals()`/`hashCode()` uses all fields, which is dangerous with lazy-loaded relationships and Hibernate proxies.
- Any `@Builder`-managed field with a default value (e.g., `boolean blocked = false`) **must** have `@Builder.Default`, or Lombok silently ignores the initializer and the field defaults to `null`/zero-value instead.
- Only mark a column `nullable = false` if every code path that creates that entity actually sets it. Mismatches here have been the single most common source of runtime bugs in this project so far — check the actual service method that builds the entity before setting a constraint.

## Security — non-negotiable pattern
- **Every** endpoint operating on a specific resource by ID must verify the caller owns/is authorized for that resource before acting. The established pattern (see `ContactServiceImpl.findOwnedContactOrThrow`) is a private helper that fetches by ID, then checks ownership against the authenticated caller's identity, throwing if it doesn't match. Apply this same pattern to any new ID-based mutation (message deletion, call actions, etc.).
- The authenticated caller's identity is **always** derived from `Authentication.getName()` (REST) or `session.getAttributes().get("phoneNumber")` (WebSocket) — **never** trust an ID/identity passed in the request body or path for "which account is this."
- REST endpoints are protected by `JwtAuthFilter` (reads the `Authorization` header). WebSocket connections are protected separately by `JwtHandshakeInterceptor` (reads a `?token=` query param at handshake, since browsers can't set custom headers during a WebSocket upgrade). These are two intentionally separate mechanisms for two different transports — don't try to unify them or "fix" `/ws/**` being in `permitAll()` in `SecurityConfig`, that's correct as-is.

## Database
- `spring.jpa.hibernate.ddl-auto=update` is in use. It reliably **adds** new tables/columns but does **not** reliably relax or narrow existing constraints (nullable, length, uniqueness). When changing an existing column's constraint, drop and recreate the affected table(s) in dev rather than trusting `update` to migrate it — this has caused real bugs before.
- Justify each database choice per-domain, don't default to one DB for everything: PostgreSQL for structured relational data (users, contacts), MongoDB for high-volume flexible-schema data (chat messages), Redis for ephemeral fast-lookup data (presence, session state). This polyglot justification is a deliberate resume-relevant design point — preserve it.

## Build discipline
- If behavior doesn't match what the source code says it should do, the first troubleshooting step is **`Build → Rebuild Project` (full rebuild)**, not incremental Run. Stale incremental compilation has been the single most recurring cause of confusing bugs in this project's history — several hours were lost to this exact pattern repeatedly. Don't skip straight to "the logic must be wrong" without ruling this out first.

## Java, not Kotlin
- All `.java` files must use pure Java syntax. The developer has a Kotlin background and has previously (accidentally) written Kotlin-only syntax (`arrayOf(...)`, `[...]` array literals) inside `.java` files, which fails to compile. Watch for this specifically if generating or reviewing code.

## Git
- Commit at logical checkpoints (a working, tested feature — not mid-implementation).
- Multi-line commit messages that explain **why**, not just what changed, matching the style already used in this repo's history.

## Testing
- A **Postman collection** already exists (`VidChatBackend.postman_collection.json` + `VidChat_Local.postman_environment.json`) covering Auth, User, Contact — extend it with new requests as new endpoints are built, rather than creating a separate/parallel test method.
- After building a feature, actually run the relevant request(s) and confirm the real response — don't mark something done based on "the code looks correct."
