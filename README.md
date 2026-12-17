# Self-Healing CI/CD Platform

This project detects CI/CD failures, classifies them with deterministic rules, proposes bounded AI repairs, and accepts a repair only after isolated Docker verification succeeds.

## Project structure

```text
backend/       Spring Boot API (Java 21, Maven)
frontend/      React + Vite developer-tool landing page
demo-app/      Small Node.js application for future Failure Lab experiments
docker/        Reserved for container assets
docs/          Project documentation
tests/         Cross-project test space
PROJECT_CONTEXT.md
```

## Prerequisites

- Java 21
- Maven 3.9+
- Node.js 20+ and npm
- Docker Desktop with the `maven:3.9-eclipse-temurin-21` image already pulled (verification never downloads images on its own network-disabled run, so pull it before going offline)

## Run the backend

From `backend`:

```powershell
mvn spring-boot:run
```

The API runs on `http://localhost:8080`. Check it with:

```powershell
Invoke-RestMethod http://localhost:8080/api/health
```

Expected response:

```json
{"status":"UP"}
```

## Configure GitHub OAuth

Create an OAuth App in GitHub under **Settings → Developer settings → OAuth Apps → New OAuth App**:

- **Application name:** `Self-Healing CI/CD Platform`
- **Homepage URL:** `http://localhost:5173`
- **Authorization callback URL:** `http://localhost:8080/api/github/callback`

The client secret and access token stay on the backend. The frontend receives only connection status and repository/branch metadata. Do not commit these values or place them in frontend files.

## Configure backend secrets locally

The backend reads GitHub OAuth and OpenRouter settings from your local, ignored [`backend/.env`](backend/.env) file through Spring Boot. Never commit that file or place credentials in frontend files.
The non-secret `GET /api/repair/status` endpoint reports whether the OpenRouter API key and model are configured, along with the selected model ID. Model IDs are not secrets; the API key value is never returned. The backend also logs the selected model at startup and when sending a request.

For a clone, create `backend\.env` in PowerShell and fill in your own values:

```powershell
@"
OPENROUTER_API_KEY=
OPENROUTER_MODEL=openai/gpt-5.2-codex
SELF_HEALING_LLM_TIMEOUT_SECONDS=90
GITHUB_CLIENT_ID=
GITHUB_CLIENT_SECRET=
GITHUB_REDIRECT_URI=http://localhost:8080/api/github/callback
GITHUB_FRONTEND_URL=http://localhost:5173
SELF_HEALING_WORKSPACE_ROOT=D:/CI-CD-Workspace
"@ | Set-Content -Path backend\.env

# Edit backend\.env, then start from the repository root:
mvn -f backend\pom.xml spring-boot:run
```

The Maven `spring-boot:run` goal uses the backend module as its working directory, so Spring Boot loads `backend/.env` whether Maven is started from the repository root or from `backend`; no `$env:` exports are required. The root `.gitignore` excludes `.env` files. Never use `VITE_` variables for backend credentials: Vite variables are frontend-visible.

## Run the frontend

In a second terminal, from `frontend`:

```powershell
npm install
npm run dev
```

Open `http://localhost:5173`. The Vite development proxy forwards `/api` requests to the backend, and the page displays the connection state.

## Run the demo app

From `demo-app`:

```powershell
npm install
npm start
```

The demo app runs on `http://localhost:3000`.

## Validation commands

```powershell
cd backend
mvn test          # includes real-Docker javac tests; they are skipped (not failed) when Docker or the image is missing
mvn package

cd ..\frontend
npm test          # result-status helpers (Node's built-in test runner)
npm run build
```

## College demo

1. Start Docker Desktop and wait until `docker version` shows a Server version.
2. Backend (from the repository root): `mvn -f backend\pom.xml spring-boot:run`. Restart it after any backend code change; it does not hot-reload.
3. Frontend (from `frontend`): `npm run dev`, then open `http://localhost:5173`.
4. Connect GitHub, select the test repository (for example `YuktaParab/Test`) and branch `self-healing-demo`, then **Continue to Pipeline** and **Checkout repository**. The checkout response identifies the selected branch and exact commit SHA.
5. Leave the build log empty and click **Detect failure and self-heal**. The backend verifies the checkout identity and clean state, then compiles an isolated copy in Docker and uses the real compiler output as the log. For a standalone demo, `code.java` must be present and is included in the javac source list shown in the result. Alternatively, paste genuine compiler output; placeholder text is never submitted.
6. Read the result: repository, branch, commit SHA, workspace, root cause, strategy, javac source files, each attempt's verification exit code and compiler output, and on SUCCESS the verified patch. The checkout itself is not changed by repair; publication creates a branch and pull request only after explicit approval.
7. To show a failed compilation cannot become SUCCESS, point at any attempt marked `VERIFICATION_FAILED` (patch discarded, exit 1), or run `mvn -f backend\pom.xml test -Dtest=StandaloneJavaRepairIntegrationTest`, which feeds a deliberately incomplete fix to real `javac` and asserts the run is not SUCCESS.

While a repair runs, the button shows the elapsed time. Every run ends with a visible result: each OpenRouter call is cut off after `SELF_HEALING_LLM_TIMEOUT_SECONDS` (default 90), no new attempt starts after `self-healing.max-duration-seconds` (default 300), and the browser gives up after 10 minutes. Set `OPENROUTER_MODEL` in `backend\.env` to select a model without changing Java source. The example `openai/gpt-5.2-codex` is a paid model; free model availability and latency are not guaranteed. The backend console logs each step (attempt, served model, verification exit code) without prompts, code or keys.

Before the demo, use a clean checkout of the selected branch and commit. Existing dirty workspaces are rejected without changing or deleting their staged or uncommitted changes. To rerun, choose a clean workspace rather than restoring files destructively.

## Architecture and implementation status

Included: GitHub OAuth and repository checkout, regex log parsing with an FSM stage detector, root-cause analysis, rule-based failure classification, confidence calculation and policy gating, repair planning, OpenRouter patch generation (strict JSON-schema output with a plain fallback), isolated patch application, Docker verification, bounded retries, and the React repair workspace.

The main workflow is:

```text
GitHub repository/branch selection
  -> checkout
  -> baseline build/test failure
  -> regex parser + FSM
  -> root-cause analysis + confidence
  -> policy decision
  -> AI patch proposal
  -> strict patch validation
  -> isolated Docker verification
  -> bounded retry on failed verification
  -> verified local repair report
```

The backend endpoints are:

- `GET /api/health`
- `GET /api/repair/status`
- `POST /api/parser/analyze`
- `POST /api/repair/plan`
- `POST /api/self-healing/run`
- `POST /api/docker/verify` (restricted to `SELF_HEALING_WORKSPACE_ROOT`)
- `GET /api/github/status`
- `GET /api/github/repos`
- `GET /api/github/repos/{owner}/{repo}/branches`
- `POST /api/github/repos/{owner}/{repo}/checkout`
- `POST /api/github/publish` (explicit approval required; never called automatically)

The verifier supports Node.js projects with `package.json`, Java/Maven projects with `pom.xml`, Gradle projects, and standalone Java repositories without Maven or Gradle. Standalone verification requires root-level `code.java`, reports the exact production Java sources passed to `javac`, disables annotation processors, and does not execute repository code. Docker networking remains disabled, so Maven/npm dependencies must already be available offline. Docker verification rejects protected files and symbolic links, applies CPU/memory/time limits, and cleans up containers.

SUCCESS is returned only when the selected clean checkout first fails verification and an isolated copy containing the proposed patch then passes the same verification. A successful patch remains isolated and is not written back to the checkout. Missing or mismatched sources, verification commands, timeouts, unreachable Docker, invalid model output, wrong target files, no-op patches and test repairs that change existing assertions are all reported as failures.

The dashboard exposes an explicit approval action for `POST /api/github/publish`; publication is never automatic. Live OpenRouter, Docker, and GitHub tests require the corresponding local services, images, credentials, and explicit operator action. Automated tests use mocked AI responses and never publish changes.
