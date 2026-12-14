# AGENTS.md

tpcoworkhub (SkillHub) is a full-stack AI Skill registry, desktop auth/model-configuration hub, and admin operations portal built with Spring Boot 2.7 / MyBatis-Plus / MySQL and Vue 3 / TypeScript / Vite. Read [README.md](README.md), [API.md](API.md), and [web/README.md](web/README.md) for deployment and product context before changing routes, contracts, or build configuration.

## Compatibility, persistence, and runtime contracts

**Database schema and upgrades.** `spring.sql.init.mode` is `never` in [src/main/resources/application.yml](src/main/resources/application.yml). Fresh Docker MySQL containers bootstrap from [docker/mysql/init.sql](docker/mysql/init.sql) (and [deploy/mysql-init-admin.sh](deploy/mysql-init-admin.sh) in production); live schema evolution runs idempotently on startup in [DatabaseMigration.java](src/main/java/com/tpcoworkhub/config/DatabaseMigration.java). Add new tables or columns to `DatabaseMigration` (and keep [src/main/resources/db/schema.sql](src/main/resources/db/schema.sql) and `docker/mysql/init.sql` aligned) without dropping or destructively rewriting existing skill, version, user, feedback, or session rows. Existing MySQL volumes keep their original database name; upgrades pass `DB_DATABASE` explicitly.

**API prefix, web base path, and gateway double-prefix.** All backend APIs live under `/tpcoworkapi/**` (plus the legacy compatibility alias `GET /api/v1/client-config`). The Vue SPA builds with `base: '/tp-cowork/'` in [web/vite.config.ts](web/vite.config.ts); [WebConfig.java](src/main/java/com/tpcoworkhub/config/WebConfig.java) maps `/tp-cowork/**` to `classpath:/static/`, and [SpaController.java](src/main/java/com/tpcoworkhub/controller/SpaController.java) forwards both `/tp-cowork/...` and unprefixed `/...` routes to `/index.html`. Production web builds default `VITE_API_GATEWAY_PREFIX=/tpcoworkapi` so browser requests go to `/tpcoworkapi/tpcoworkapi/**` for intranet Nginx stripping ([deploy/nginx-tpcoworkapi.conf](deploy/nginx-tpcoworkapi.conf)), while desktop clients and local Compose (`VITE_API_GATEWAY_PREFIX=""`) call `/tpcoworkapi/**` directly.

**Desktop client contracts.** Preserve backward compatibility across three desktop integration surfaces: browser login callback ([doc/desktop-auth.md](doc/desktop-auth.md)), New API / fallback model config delivery ([doc/desktop-new-api-integration.md](doc/desktop-new-api-integration.md)), and hybrid heartbeat/legacy online presence ([doc/desktop-presence-integration.md](doc/desktop-presence-integration.md)). `GET /tpcoworkapi/client-config` returns a bare JSON object (not wrapped in `Result<T>`) with `Cache-Control: no-store`. When model fallback is enabled in [FallbackModelService.java](src/main/java/com/tpcoworkhub/service/FallbackModelService.java), `client-config` returns the backup provider's `baseURL`, decrypted `apiKey` (or `no-key` for keyless intranet providers), `fallbackRevision`, `models`, and `defaultModel` directly to the desktop; SkillHub does not expose a chat relay endpoint.

**Skill file-bundle model.** Skills are immutable versioned file collections ([doc/skill-file-collection-spec.md](doc/skill-file-collection-spec.md)), not single `content` strings. Semver (`major.minor.patch` via [SkillVersionNumber.java](src/main/java/com/tpcoworkhub/common/SkillVersionNumber.java)) is strictly increasing across all historical versions including withdrawn ones; withdrawn version numbers stay permanently reserved.

## Repository layout

```
pom.xml                                  Spring Boot 2.7.18 / Java 8 / MyBatis-Plus 3.5.3.1 / MySQL 8 connector
src/main/java/com/tpcoworkhub/
  TpcoworkhubApplication.java            Entry point (@EnableScheduling, @MapperScan("com.tpcoworkhub.mapper"))
  auth/                                  AuthInterceptor, AuthUser, DesktopHandoffCodeService, TokenService,
                                         LoginResponse, LoginPasswordEncryption
  common/                                Result<T> envelope, SkillVersionNumber (strict semver validation/comparison)
  config/                                DatabaseMigration, MybatisPlusConfig, NewApiProperties, WebConfig
  controller/                            REST & SPA controllers: Users, Skills, SkillVersions, Convex, ClientConfig,
                                         ClientPresence, FallbackModel, Feedback, FeedbackAdmin, OnlineUsersAdmin,
                                         Plugins, Spa
  entity/                                MyBatis-Plus entities: Users, Skills, SkillVersion, SkillVersionFile,
                                         Feedback, CoworkClientSession
  mapper/                                MyBatis-Plus mappers for each entity table
  security/                              SkillSecurityScanner, ScanReport, SecurityFinding, Severity
  service/                               SkillsService(+Impl), UsersService(+Impl), NewApiClientConfigService,
                                         FallbackModelService, FallbackChatRelay (model catalog discovery),
                                         ClientPresenceService, PluginCatalogService, ClientModelConfiguration
src/main/resources/
  application.yml                        Server, MySQL, MyBatis-Plus, auth, New API, plugin catalog, scanner config
  db/                                    Reference schema.sql and local seed data.sql (not auto-run; see DatabaseMigration)
  static/                                Pre-built SPA bundle served by Spring Boot (overwritten in Docker builds)
src/test/java/com/tpcoworkhub/           JUnit 5 + MockMvc contract and unit tests (auth/, common/, config/, security/, service/)
web/                                     Vue 3 + TypeScript + Vite 8 + Tailwind CSS v4 + Vue Router 4 SPA (web/README.md)
  src/lib/                               api-url, api, auth, desktop-auth, i18n, login-encryption, messages,
                                         online-room, plugins, skill-file
  src/views/                             Home, SkillDetail, Publish, Login, DesktopAuthorize, AdminReview,
                                         ModelFallback, Plugins, PluginDetail, and admin/ (AdminLayout, Feedback, OnlineStudyRoom)
  src/components/                        Shared UI components (PluginIcon)
  src/styles/                            Global and admin stylesheets (styles.css, admin.css, plugins.css)
  tests/                                 Node native test runner suites (api-url, i18n, login-encryption, online-room,
                                         plugins, security-i18n, skill-file)
docker/mysql/init.sql                    Initial MySQL schema + local default admin seed
deploy/                                  Caddyfile, mysql-init-admin.sh, nginx-tpcoworkapi.conf
doc/                                     Integration specs: desktop-auth, desktop-new-api-integration,
                                         desktop-presence-integration, skill-file-collection-spec
Dockerfile                               Multi-stage build: Node 20 web-builder -> Maven 3.8/JDK 8 -> Temurin 8 JRE
docker-compose.yml                       Local MySQL 5.7 + App (VITE_API_GATEWAY_PREFIX="")
docker-compose.prod.yml                  Production MySQL 5.7 + App + Caddy HTTPS
deploy.sh                                Local Docker Compose build and launch script
.env.production.example                  Production environment variable template
API.md / README.md                       HTTP/Convex API contract and project operations guide
```

## Commands

```sh
# Local backend (requires MySQL; pom.xml targets Java 8)
docker compose up -d mysql
mvn spring-boot:run
mvn test                                                    # all Java unit and MockMvc contract tests
mvn -Dtest=ClientConfigContractTest test                    # run a single Java test class
mvn clean package                                           # build target/tpcoworkhub-1.0.0.jar

# Frontend (run inside web/)
cd web && npm install                                       # Dockerfile uses npm install --legacy-peer-deps; bun.lock also present
cd web && npm run dev                                       # http://localhost:3001/tp-cowork/, proxies /tpcoworkapi -> :8080
cd web && npm test                                          # node --test tests/*.test.mjs (logic + i18n + scanner title checks)
cd web && npm run build                                     # vue-tsc -b && vite build (production double prefix /tpcoworkapi)
cd web && VITE_API_GATEWAY_PREFIX='' npm run build          # local build calling Spring Boot single-prefix /tpcoworkapi directly
cd web && npm run preview                                   # preview built web/dist

# Containers
./deploy.sh                                                 # local docker compose build app && docker compose up -d
docker compose up -d --build                                # local full-stack container on http://localhost:8080
docker compose --env-file .env.production -f docker-compose.prod.yml up -d --build
```

### Run relevant checks locally

Match verification to the changed surface and report only commands actually executed:

- **Backend auth, login, client-config, presence, or feedback:** run targeted suites with `mvn -Dtest=LoginContractTest,ClientConfigContractTest,ClientPresenceContractTest,FeedbackContractTest test`.
- **Skill publishing, versioning, or security scanner:** run `mvn -Dtest=SkillVersionNumberTest,SkillsVersionPublishingTest,SkillsVersionManagementTest,SkillSecurityScannerTest test`, and if scanner rule titles changed, run `cd web && npm test` (`security-i18n.test.mjs`).
- **Model fallback or plugin catalog:** run `mvn -Dtest=FallbackModelContractTest,PluginCatalogTest test`.
- **SPA routes or static asset paths:** run `mvn -Dtest=WebBasePathTest test` and `cd web && npm run build`.
- **Frontend logic, views, i18n, or gateway URLs:** run `cd web && npm test && npm run build`.

## Secrets / .env

Never commit `.env`, `.env.production`, real credentials, New API management PATs, or personal `sk-` model keys. All runtime configuration is defined in [src/main/resources/application.yml](src/main/resources/application.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.prod.yml](docker-compose.prod.yml), and [.env.production.example](.env.production.example):

- **Database:** `DB_HOST`, `DB_PORT`, `DB_DATABASE` (default `tpcoworkhub`), `DB_USERNAME`, `DB_PASSWORD` (prod compose maps `TPCOWORKHUB_DB_PASSWORD`, plus `TPCOWORKHUB_ADMIN_PASSWORD` for initial `admin` seed in [deploy/mysql-init-admin.sh](deploy/mysql-init-admin.sh)).
- **Auth & fallback key encryption:** `TPCOWORKHUB_AUTH_SECRET` (HMAC-SHA256 token signing secret in [TokenService.java](src/main/java/com/tpcoworkhub/auth/TokenService.java) and key-derivation seed for AES-GCM encryption of `model_fallback.encrypted_key` in [FallbackModelService.java](src/main/java/com/tpcoworkhub/service/FallbackModelService.java) — rotating it invalidates active tokens and decryptability of saved fallback provider keys), `TPCOWORKHUB_AUTH_TTL_MS` (default 7d), `TPCOWORKHUB_AUTH_REFRESH_TTL_MS` (default 30d), `TPCOWORKHUB_AUTH_DESKTOP_HANDOFF_TTL_MS` (default 30000 ms, valid 5000–120000 ms), `TPCOWORKHUB_AUTH_CLIENT_ID`, `TPCOWORKHUB_AUTH_ISSUER`, `TPCOWORKHUB_AUTH_LICENSE`.
- **New API integration:** `NEWAPI_API_URL` (server-reachable root, e.g. with `/modelgw`, no `/v1`), `NEWAPI_PUBLIC_BASE_URL` (desktop-reachable, must end with `/v1`), `NEWAPI_MANAGEMENT_TOKEN` (server-only PAT with `api_key:read` and `api_key:reveal`, never a model `sk-` key), `NEWAPI_MANAGEMENT_USER_ID`, `NEWAPI_BINDINGS_JSON` (default `{}` for unique-username lookup; overrides map SkillHub user ID to token ID or `{userId, tokenId, managementToken}`), `NEWAPI_DEFAULT_MODEL`, `NEWAPI_TIMEOUT_MS` (default `4000`).
- **Scanner, plugins, web build, & prod TLS:** `TPCOWORKHUB_SCAN_BLOCK_SEVERITY` (`critical` / `high` / `medium` / `low` / `none`, default `critical`), `TPCOWORKHUB_PLUGIN_CATALOG_URL` (default `https://api.skillhub.cn`), `VITE_API_GATEWAY_PREFIX` (`''` or `/tpcoworkapi`), `TPCOWORKHUB_DOMAIN` ([deploy/Caddyfile](deploy/Caddyfile)), `JAVA_OPTS`.

## Conventions

- **Java 8 and Spring Boot 2.7 compatibility:** keep backend code compatible with JDK 8 (`<java.version>1.8</java.version>` in [pom.xml](pom.xml)) and `javax.servlet.*` (never `jakarta.servlet.*` or Java 9+ APIs such as `List.of`, `var`, `String.isBlank`, or `InputStream.readAllBytes`).
- **Explicit auth registration and per-action checks:** [AuthInterceptor.java](src/main/java/com/tpcoworkhub/auth/AuthInterceptor.java) protects an explicit URL allowlist in [WebConfig.java](src/main/java/com/tpcoworkhub/config/WebConfig.java) and rejects refresh tokens as Bearer credentials. Add any new authenticated REST endpoint to `WebConfig.addInterceptors`. `/tpcoworkapi/convex/**` is intentionally outside `AuthInterceptor` because it serves both anonymous public queries and authenticated actions; enforce user/owner/admin authorization explicitly inside [ConvexController.java](src/main/java/com/tpcoworkhub/controller/ConvexController.java).
- **Re-verify admin and user state from the database:** stateless HMAC tokens carry the role at issuance time; admin and sensitive endpoints (`FallbackModelController`, `FeedbackAdminController`, `OnlineUsersAdminController`, `ClientConfigController`, `ClientPresenceController`) must load the current user via `UsersService.getById` and check current existence/role rather than trusting token claims alone.
- **Preserve login wire compatibility:** `POST /tpcoworkapi/users/login` decrypts `passwordHash` with AES-128-CFB/NoPadding (`thanks,pig4cloud` Latin1 key/IV, Base64) only when `Authorization: Basic cGlnOlRwYW0xMjM0NTYh` is present ([LoginPasswordEncryption.java](src/main/java/com/tpcoworkhub/auth/LoginPasswordEncryption.java), [web/src/lib/login-encryption.ts](web/src/lib/login-encryption.ts)). Invalid Basic headers or invalid ciphertext must fail with generic 401 (never fall back to plaintext); desktop clients omitting Basic retain their existing request contract.
- **Explicit soft deletion via `deleted_at`:** although [src/main/resources/application.yml](src/main/resources/application.yml) sets MyBatis-Plus `logic-delete-field: deleted`, entities (`Skills`, `SkillVersion`) do not use `@TableLogic` and instead track soft deletion with `deleted_at` (`BIGINT` epoch ms). Filter `.isNull(Skills::getDeletedAt)` / `.isNull(SkillVersion::getDeletedAt)` on active queries, while keeping withdrawn `SkillVersion` rows in semver monotonicity checks.
- **Serialize skill version mutations:** publishing locks the publisher row (`users ... FOR UPDATE`) and withdrawing/switching current version locks the skill row (`skills ... FOR UPDATE`) inside `@Transactional` methods in [SkillsServiceImpl.java](src/main/java/com/tpcoworkhub/service/impl/SkillsServiceImpl.java). Authors switching current version reset `approvalStatus` to `pending` and clear `rejectionReason`; admins preserve `approvalStatus`.
- **Bump `SkillSecurityScanner.VERSION` on rule changes:** [SkillSecurityScanner.java](src/main/java/com/tpcoworkhub/security/SkillSecurityScanner.java) is deterministic and stateless; bump `VERSION` whenever rules change so stored reports auto-rescan on read/review. Every rule title added to `SkillSecurityScanner` must also be added to [web/src/lib/messages.ts](web/src/lib/messages.ts) (`web/tests/security-i18n.test.mjs` enforces exact coverage).
- **Route all frontend API requests through `apiUrl`:** every `/tpcoworkapi/...` URL in `web/src/` must pass through [web/src/lib/api-url.ts](web/src/lib/api-url.ts) so production gateway double-prefixing and local single-prefix builds both work without double-wrapping.
- **Keep SPA routes synchronized with Spring Boot:** every route added to [web/src/router.ts](web/src/router.ts) must be registered in both `prefixedApp()` (`/tp-cowork/...`) and `app()` (`/...`) in [SpaController.java](src/main/java/com/tpcoworkhub/controller/SpaController.java) and covered by [WebBasePathTest.java](src/test/java/com/tpcoworkhub/config/WebBasePathTest.java). Note that `/plugins/*` currently redirects to `home` in `web/src/router.ts` while backend `/tpcoworkapi/plugins/**` remains active and tested.
- **Frontend UI copy is dictionary-owned:** wrap all user-visible strings in `t('中文原文', params)` via [web/src/lib/i18n.ts](web/src/lib/i18n.ts) and add matching English entries (with identical `{placeholder}` names) in [web/src/lib/messages.ts](web/src/lib/messages.ts). [web/tests/i18n.test.mjs](web/tests/i18n.test.mjs) and [web/tests/online-room.test.mjs](web/tests/online-room.test.mjs) mechanically reject untranslated Han text in `App.vue`, `web/src/views/*.vue`, and `web/src/views/admin/*.vue`. Never translate author-authored skill metadata or uploaded files. Browser storage keys are `tpcoworkhub.token` and `tpcoworkhub.locale`.
- **Node-runnable TypeScript in `web/src/lib/`:** `web/tests/*.test.mjs` imports `../src/lib/*.ts` directly under `node --test`. Keep `.ts` extensions on relative imports and stay within `erasableSyntaxOnly: true` ([web/tsconfig.app.json](web/tsconfig.app.json)) — avoid TypeScript `enum`, `namespace`, and constructor parameter properties.
- **Presence compatibility rules:** in [ClientPresenceService.java](src/main/java/com/tpcoworkhub/service/ClientPresenceService.java), heartbeat window is 3 minutes (`180_000` ms) and legacy `client_config` fallback window is 7 minutes (`420_000` ms); `GET /tpcoworkapi/client-config` carrying a valid non-`legacy` `X-Cowork-Device-Id` must skip writing `legacy`, and both `heartbeat` and last-device `offline` must mark stale `legacy` sessions offline. Keep version normalization stripping leading `v`/`V` consistent with [web/src/lib/online-room.ts](web/src/lib/online-room.ts).
- **Files end with one trailing newline** and clean whitespace (`git diff --cached --check`).

## Defensive patterns

- **Never follow redirects with credentials:** both [NewApiClientConfigService.java](src/main/java/com/tpcoworkhub/service/NewApiClientConfigService.java) and [FallbackChatRelay.java](src/main/java/com/tpcoworkhub/service/FallbackChatRelay.java) disable automatic redirects (`setInstanceFollowRedirects(false)`); `FallbackChatRelay.listModels` strips `Authorization` on cross-origin redirects. Never echo or log upstream response bodies, management PATs, or model keys on failure.
- **Enforce `Cache-Control: no-store`** on all credential, model-config, presence, user-issue, and admin endpoints.
- **Lock down desktop browser auth callbacks:** [web/src/lib/desktop-auth.ts](web/src/lib/desktop-auth.ts) accepts only `http://127.0.0.1:<port>/callback` with a 43-character Base64URL `state` and rejects userinfo, extra paths, query strings, and fragments; never forward `refreshToken` through browser authorization callbacks.
- **Validate all uploaded skill and feedback payloads at the server boundary:** [SkillsServiceImpl.java](src/main/java/com/tpcoworkhub/service/impl/SkillsServiceImpl.java) enforces path sanitization matching TP Cowork `safeResource()` (no absolute paths, backslashes, colons `:`, NUL characters, `.`, `..`, `.git`, `.toolbox-install.json`, hidden segments, or case/NFC/prefix conflicts), UTF-8 text decoding without NUL bytes, UTF-8 BOM stripping with consistent `size`/`sha256` on `SKILL.md` and `toolbox.json`, exact root `SKILL.md` presence, strict YAML frontmatter validation ([SkillFrontmatter.java](src/main/java/com/tpcoworkhub/common/SkillFrontmatter.java)), Markdown relative resource link verification (skipping code blocks), `toolbox.json` `requiredFiles`/`checksums` verification, optional `preserveExistingFiles` incremental merge on updates, and size/count caps (1 MB/file, 10 MB total, 200 files). [FeedbackController.java](src/main/java/com/tpcoworkhub/controller/FeedbackController.java) validates PNG/JPEG/WebP magic bytes and ZIP headers/EOCD markers before persistence and derives deterministic UUIDs from `userId:type:requestId` for idempotent retries.
- **Prevent XSS in third-party Markdown and links:** [web/src/lib/plugins.ts](web/src/lib/plugins.ts) renders Markdown with `html: false`, restricts links/images to `http:` / `https:`, adds `rel="noopener noreferrer"`, and enforces `referrerpolicy="no-referrer"`.
- **Optimistic concurrency and response redaction for fallback settings:** [FallbackModelService.java](src/main/java/com/tpcoworkhub/service/FallbackModelService.java) requires matching `revision` on `PUT /tpcoworkapi/admin/model-fallback` (returning HTTP 409 on conflict), never returns raw or encrypted keys (`@JsonIgnore` on `encryptedKey`, exposing only `keyConfigured`), and reuses a saved key only when `baseURL` is unchanged.

## Type safety and documentation

Frontend TypeScript builds through `vue-tsc -b` with `noUnusedLocals`, `noUnusedParameters`, `erasableSyntaxOnly`, and `noFallthroughCasesInSwitch` ([web/tsconfig.app.json](web/tsconfig.app.json), [web/tsconfig.node.json](web/tsconfig.node.json)). Keep backend and frontend types explicit without silent `any` escapes.

Write concise, direct contract comments describing invariants, failure behavior, and wire compatibility rather than narrating control flow. Keep documentation in current-state prose using one physical line per paragraph, and update affected docs ([README.md](README.md), [API.md](API.md), [web/README.md](web/README.md), and `doc/*.md`) in the same change as behavior or contract updates.

## Editing these instructions

`CLAUDE.md` symlinks `AGENTS.md` at the repository root; edit `AGENTS.md`. Keep each rule self-contained and terse, and link to [README.md](README.md), [API.md](API.md), [web/README.md](web/README.md), or `doc/` for detailed procedures and schemas. Every path, script, environment variable, and command named here must exist in this repository.
