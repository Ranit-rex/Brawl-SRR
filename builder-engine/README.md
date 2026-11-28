# Brawl SSR Build Engine

Standalone Android Gradle build service. It does not use GitHub Actions or GitHub artifacts.

## API
- `GET /health`
- `GET /api/builds`
- `POST /api/builds` multipart field `source` (a ZIP containing an Android Gradle project)
- `GET /api/builds/:id/logs`
- `GET /api/builds/:id/apk`

All /api routes require `x-builder-key`.

## Runtime configuration
- `BUILDER_API_KEY`: required shared secret
- `DATA_DIR`: persistent storage path (default /var/data)
- `PORT`: HTTP port (default 10000)

Mount a persistent disk at /var/data. Android Gradle builds need substantial memory; use a service with at least 4 GB RAM and a persistent disk. A 512 MB free instance is not suitable for compiling Android projects.
