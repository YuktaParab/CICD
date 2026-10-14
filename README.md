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

Set these environment variables before starting the backend:

```powershell
$env:GITHUB_CLIENT_ID = "your-oauth-app-client-id"
$env:GITHUB_CLIENT_SECRET = "your-oauth-app-client-secret"
$env:GITHUB_REDIRECT_URI = "http://localhost:8080/api/github/callback"
$env:GITHUB_FRONTEND_URL = "http://localhost:5173"
```

The client secret and access token stay on the backend. The frontend receives only connection status and repository/branch metadata. Do not commit these values or place them in frontend files.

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

## Milestone 1 scope

Included: project structure, Spring Boot health API, backend test, React/Vite foundation page, backend connectivity indicator, and a minimal Node.js demo app.

Not included yet: GitHub OAuth, LLM integration, CI repair orchestration, Docker verification, PostgreSQL, retry logic, root cause analysis, repair planning, or GitHub pull request creation.
