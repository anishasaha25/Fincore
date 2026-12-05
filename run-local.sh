#!/usr/bin/env bash
# FinCore: run the whole platform locally with no Docker and no database install.
#   API  → http://localhost:8080   (embedded PostgreSQL 16, data kept in backend/.local-pg)
#   App  → http://localhost:5173
# Usage: ./run-local.sh            start API + web app
#        ./run-local.sh api        API only
#        ./run-local.sh reset      wipe the local database (demo data is re-seeded on next start)
set -euo pipefail
cd "$(dirname "$0")"

if [[ "${1:-}" == "reset" ]]; then
  rm -rf ./backend/.local-pg && echo "Local database removed. It will be re-seeded on next start."
  exit 0
fi

# Java 25: use JAVA_HOME only if it really is 25, else Homebrew's openjdk@25, else macOS java_home.
is25() { [[ -x "$1/bin/java" ]] && "$1/bin/java" -version 2>&1 | grep -q 'version "25'; }
if ! is25 "${JAVA_HOME:-/nonexistent}"; then
  for c in /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
           /usr/local/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
           "$(/usr/libexec/java_home -v 25 2>/dev/null || true)"; do
    if is25 "$c"; then export JAVA_HOME="$c"; break; fi
  done
fi
if ! is25 "${JAVA_HOME:-/nonexistent}"; then
  echo "Java 25 is required. Install it with: brew install openjdk@25" >&2
  exit 1
fi

# Settings from .env (git-ignored), e.g. GROQ_API_KEY for the optional AI features.
if [[ -f .env ]]; then set -a; source .env; set +a; fi

# A fresh signing secret per run: nothing secret is stored in the repository.
export FINCORE_JWT_SECRET="${FINCORE_JWT_SECRET:-$(openssl rand -base64 48)}"

echo "Building API..."
(cd backend && ./mvnw -q -B -DskipTests compile dependency:build-classpath \
    -Dmdep.outputFile=target/runtime-classpath.txt -Dmdep.includeScope=runtime)
# Run from a private copy of the classes: IDEs (e.g. the VS Code Java extension) rebuild
# target/classes in the background, which would pull classes out from under a running server.
rm -rf backend/target/run-classes && cp -R backend/target/classes backend/target/run-classes

(cd backend && exec "$JAVA_HOME/bin/java" -XX:TieredStopAtLevel=1 \
    -cp "target/run-classes:$(cat target/runtime-classpath.txt)" \
    com.fincore.FinCoreApplication --spring.profiles.active=local) &
API_PID=$!
trap 'kill $API_PID 2>/dev/null || true' EXIT

echo "Starting API (first run downloads dependencies and seeds demo data)..."
for _ in $(seq 1 180); do
  curl -sf http://localhost:8080/actuator/health/readiness >/dev/null 2>&1 && break
  kill -0 $API_PID 2>/dev/null || { echo "API failed to start" >&2; exit 1; }
  sleep 1
done
echo "API ready on http://localhost:8080  (OpenAPI: http://localhost:8080/swagger-ui.html)"

if [[ "${1:-}" == "api" ]]; then
  wait $API_PID
  exit 0
fi

cd frontend
[[ -d node_modules ]] || npm install --no-audit --no-fund
npx vite --port 5173 --strictPort --open
