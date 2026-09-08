# Repository Guidelines

## Project Structure & Module Organization

- `runtime/` contains the Java 21 Spring Boot backend. Production code is under `src/main/java/com/example/devsim`, configuration and Flyway migrations under `src/main/resources`, and JUnit tests under `src/test/java`.
- `web/` is the React 18, TypeScript, and Vite client. Keep pages in `src/pages`, shared UI in `src/components`, API code in `src/api`, and reusable behavior in `src/hooks` or `src/utils`.
- `schemas/` defines the versioned task JSON Schema; keep its runtime copy in `runtime/src/main/resources/schemas/` synchronized.
- `task-packages/` holds example tasks and their fixtures. `deploy/` contains Docker deployment assets, `scripts/` contains smoke/E2E checks, and `docs/adr/` records architectural decisions.

## Build, Test, and Development Commands

```bash
cd runtime && mvn test                 # compile and run backend tests
cd runtime && mvn package -DskipTests  # build target/devsim-runtime.jar
cd runtime && mvn spring-boot:run      # run the API locally
cd web && npm ci                       # install locked frontend dependencies
cd web && npm run dev                  # start Vite on port 5173
cd web && npm run build                # type-check and create web/dist
docker compose -f deploy/docker-compose.yml up -d  # start PostgreSQL
```

Validate a task package with `java -jar runtime/target/devsim-runtime.jar task validate task-packages/redis-install-and-configure`. Run the relevant script in `scripts/` for integration changes; these may require Docker and a running application.

## Coding Style & Naming Conventions

Use four spaces in Java and two spaces in TypeScript/CSS. Follow existing Spring layering (`api`, `application`, `domain`, `infrastructure`) and package names under `com.example.devsim`. Java types use `PascalCase`; methods and fields use `camelCase`. React components and page files use `PascalCase.tsx`; hooks begin with `use`. TypeScript is strict. No repository-wide formatter or linter is configured, so match nearby code and keep imports tidy.

## Testing Guidelines

Backend tests use JUnit 5 through `spring-boot-starter-test`. Name tests `*Test.java` and mirror the production package. Add focused state-machine, checker, and service tests for behavior changes. The frontend currently has no automated test runner; `npm run build` is the required type-safety check. Update smoke scripts when API or end-to-end flows change.

## Commit & Pull Request Guidelines

Recent history favors concise Conventional Commit prefixes such as `feat:`, `fix:`, and `docs:`; keep the subject imperative and describe one logical change. Pull requests should explain behavior and risk, list verification commands, link the issue or ADR, and include screenshots for UI changes. Call out schema, migration, environment-variable, or deployment impacts explicitly; never commit credentials or local `.env` files.
