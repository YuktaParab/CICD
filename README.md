# Self-Healing CI/CD Platform

Milestone 1 establishes the local project foundation for a platform that detects CI/CD failures, proposes repairs, and verifies them before acceptance.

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
The non-secret `GET /api/repair/status` endpoint reports only whether the OpenRouter API key and model are configured; it never returns their values.

For a clone, create `backend\.env` in PowerShell and fill in your own values:

```powershell
@"
OPENROUTER_API_KEY=
OPENROUTER_MODEL=
GITHUB_CLIENT_ID=
GITHUB_CLIENT_SECRET=
GITHUB_REDIRECT_URI=http://localhost:8080/api/github/callback
GITHUB_FRONTEND_URL=http://localhost:5173
SELF_HEALING_WORKSPACE_ROOT=D:/CI-CD-Workspace
"@ | Set-Content -Path backend\.env

# Edit backend\.env, then start from the repository root:
mvn -f backend\pom.xml spring-boot:run
```

Spring Boot is configured to load `backend/.env` when Maven is started from the repository root or from `backend`; no `$env:` exports are required. The root `.gitignore` excludes `.env` files. Never use `VITE_` variables for backend credentials: Vite variables are frontend-visible.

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
mvn test
mvn package

cd ..\frontend
npm run build
```

## Current implementation scope

Included: GitHub OAuth and repository checkout, log parsing and failure classification, root-cause analysis, repair planning, OpenRouter patch generation, isolated patch application, Docker verification, bounded retries, and the React repair workspace.

The verifier supports Node.js projects with `package.json` and Java/Maven projects with `pom.xml`. Node verification uses `npm install --ignore-scripts`, `npm run build`, and `npm test`. Maven verification uses `mvn -B -DskipTests package` and `mvn -B test` in a Java 21 Maven container. Docker networking remains disabled, so dependencies must already be available through the project's checkout/container cache for offline verification.

Verified repairs are written back to the unchanged checked-out target file locally. An explicit, approval-gated GitHub publication endpoint can create a dedicated branch, commit only the verified file through the GitHub Git API, and open a pull request; publication is never automatic and was not performed by the local repair workflow.
