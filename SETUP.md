# Setting up FinCore on a new computer

This guide takes a computer with nothing installed to a running FinCore.

| Your computer | Use |
|---|---|
| macOS (Apple Silicon or Intel) | [Option A: run locally](#option-a-run-locally-recommended) |
| Linux x86-64 | [Option A](#option-a-run-locally-recommended) |
| Windows 10 or 11 | [Option A inside WSL2](#windows-use-wsl2), or [Option B](#option-b-docker) |
| Linux on ARM (aarch64) | [Option B: Docker](#option-b-docker) |

Option A needs no Docker and no database install: FinCore starts its own PostgreSQL 16.
Option B runs the full stack (PostgreSQL, Redis, Kafka, API, web) in containers.

---

## Option A: run locally (recommended)

### Step 1. Install the tools

You need **Git**, **Java 25 (JDK)**, **Node.js** (20.19 or later in the 20 line, or 22.12 or later),
`curl` and `openssl`. Maven is not needed: the project includes a wrapper that downloads it.

#### macOS

Install [Homebrew](https://brew.sh) if you don't have it, then:

```bash
brew install git openjdk@25 node
```

`curl` and `openssl` come with macOS.

#### Linux (Ubuntu or Debian)

```bash
sudo apt update
sudo apt install -y git curl openssl zip unzip
```

Java 25, using [SDKMAN](https://sdkman.io):

```bash
curl -s "https://get.sdkman.io" | bash
source "$HOME/.sdkman/bin/sdkman-init.sh"
sdk list java | grep "25.*-tem"        # pick the newest Temurin 25 identifier
sdk install java <identifier>          # answer Y to make it the default
echo "$JAVA_HOME"                      # must print a path
```

Node.js, using [nvm](https://github.com/nvm-sh/nvm#installing-and-updating) (the `apt` version is
often too old): install nvm from that page, open a new terminal, then:

```bash
nvm install 22
```

On Linux, `JAVA_HOME` must point to the Java 25 folder. SDKMAN sets it for you. If you installed
Java another way, add `export JAVA_HOME=/path/to/jdk-25` to `~/.bashrc`.

#### Windows: use WSL2

FinCore's start script is a Bash script, so on Windows it runs inside Linux.

1. Open **PowerShell as Administrator** and run `wsl --install -d Ubuntu`, then restart if asked.
2. Open **Ubuntu** from the Start menu and create a user name and password.
3. Follow the **Linux** steps above inside that Ubuntu window.
4. Clone into your Linux home folder (`cd ~`), not under `/mnt/c/`. The database is slow and can
   fail on the Windows drive.

The app opens in your normal Windows browser at http://localhost:5173.

### Step 2. Check the versions

```bash
git --version
node -v                       # v20.19+ or v22.12+
echo "$JAVA_HOME"             # Linux/WSL: a JDK 25 path
"$JAVA_HOME/bin/java" -version   # Linux/WSL: must say version "25..."
```

On macOS you can skip the Java lines: the script finds Homebrew's `openjdk@25` by itself.

### Step 3. Download the project

```bash
git clone https://github.com/anishasaha25/Fincore.git
cd Fincore
```

### Step 4. Start FinCore

```bash
./run-local.sh
```

The first start downloads Maven, the Java libraries and the web packages, so it needs an internet
connection and takes a few minutes. Later starts are much quicker. When it is ready:

| Part | Address |
|---|---|
| Web app (opens by itself on most systems) | http://localhost:5173 |
| API | http://localhost:8080 |
| API documentation | http://localhost:8080/swagger-ui.html |

Keep that terminal open. Press `Ctrl+C` to stop everything.

### Step 5. Sign in

The first start creates demo people and four months of demo data. On the login page, choose
**Launch demo** to sign in with one click, or type an email below. The password for all of them is
`FinCore-Demo-2026`.

| Role | Email |
|---|---|
| Customer (Anisha Saha) | `anisha@fincore.local` |
| Customer (Biswanath Saha) | `biswanath@fincore.local` |
| Admin (Manasi Saha) | `admin@fincore.local` |
| Auditor (Sattwik Sarkar) | `auditor@fincore.local` |

These accounts exist only in the local demo database.

### Step 6. Turn on the AI features (optional, free)

Without a key, FinCore works fully and the AI features stay switched off.

1. Sign in at [console.groq.com/keys](https://console.groq.com/keys) and create a key.
2. In the `Fincore` folder, run this with your own key:
   ```bash
   echo 'GROQ_API_KEY=your-key-here' >> .env
   ```
3. Stop FinCore (`Ctrl+C`) and run `./run-local.sh` again.

`.env` is ignored by Git, so the key is never uploaded. Never paste a key into a file that Git
tracks. Each computer needs its own `.env`. See `.env.example` for optional settings.

Questions to the assistant send a summary of the signed-in customer's data to Groq, including
first names and the last four digits of account numbers. Details: [docs/modules/07-ai.md](docs/modules/07-ai.md).

---

## Option B: Docker

Works on any computer with [Docker Desktop](https://www.docker.com/products/docker-desktop/)
(or Docker Engine with the Compose plugin). Java and Node are not needed.

```bash
git clone https://github.com/anishasaha25/Fincore.git
cd Fincore
cp .env.example .env
```

Edit `.env` and set:

| Setting | Value |
|---|---|
| `FINCORE_DB_PASSWORD` | Any strong password |
| `FINCORE_JWT_SECRET` | The output of `openssl rand -base64 48` |
| `FINCORE_ADMIN_EMAIL`, `FINCORE_ADMIN_PASSWORD` | Your first admin login (password of 12 characters or more) |
| `FINCORE_AUDITOR_EMAIL`, `FINCORE_AUDITOR_PASSWORD` | Optional read-only login |
| `GROQ_API_KEY` | Optional, for the AI features |

```bash
docker compose up --build
```

Open http://localhost:8081. The Docker stack starts with an **empty database**: there are no demo
people. Register a customer in the web app, then sign in as your admin to deposit money.

Stop with `Ctrl+C`, then `docker compose down`. Adding `-v` also deletes the database.

---

## Running the tests

```bash
cd backend
./mvnw verify               # backend tests, on a real PostgreSQL 16 and an in-JVM Kafka
cd ../frontend
npm ci && npm run build     # type check and production build of the web app
```

`JAVA_HOME` must point to Java 25 for `./mvnw`. On macOS:

```bash
export JAVA_HOME="$(brew --prefix openjdk@25)/libexec/openjdk.jdk/Contents/Home"
```

The same two checks run on GitHub for every push (`.github/workflows/ci.yml`).

---

## Everyday commands

| Command | What it does |
|---|---|
| `./run-local.sh` | Starts the API and the web app |
| `./run-local.sh api` | Starts the API only |
| `./run-local.sh reset` | Deletes the local database; demo data returns on the next start |
| `git pull` | Gets the latest changes |

## Moving to another computer

Git carries the source code, the database schema and the demo data generator. These stay on each
computer and are created again where needed:

| Not in Git | On a new computer |
|---|---|
| `.env` (your keys and secrets) | Create it again (step 6) |
| `backend/.local-pg` (local database) | Created and seeded on first start |
| `node_modules`, `target`, `dist` | Downloaded or built on first start |

## Troubleshooting

| Problem | Fix |
|---|---|
| `Java 25 is required` | Install JDK 25. On Linux or WSL, set `JAVA_HOME` to its folder and open a new terminal. |
| `permission denied: ./run-local.sh` | Run `chmod +x run-local.sh backend/mvnw`. This can happen after downloading a ZIP instead of cloning. |
| `bad interpreter` or `\r: command not found` | The files have Windows line endings. Clone again inside WSL. |
| Port 8080, 5173 or 54329 is already in use | Find the program with `lsof -i :8080` (change the number) and stop it. |
| `API failed to start` | Read the error above that line. For database errors on an old local copy, run `./run-local.sh reset`. |
| The database won't start on Linux | Don't run as `root`; PostgreSQL refuses to. Use a normal user. |
| Web errors mentioning Node or Vite | Check `node -v`, then delete `frontend/node_modules` and start again. |
| "AI is switched off" | Add `GROQ_API_KEY` to `.env` and restart. |
| AI says to try again in a few seconds | Groq's free tier limits requests per minute. Wait and retry. |
