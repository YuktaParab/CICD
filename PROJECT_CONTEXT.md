# Self-Healing CI/CD Platform

## 1. Project Objective

Build a GitHub-integrated self-healing CI/CD platform that automatically detects CI/CD failures, analyzes their root cause, plans a repair, generates a candidate source-code patch using an LLM, independently verifies the patch inside Docker, and creates a GitHub repair branch and pull request only when the repair passes verification.

The platform is intended as a BE Computer Engineering major project and should also be strong enough to demonstrate during software engineering placements.

## 2. Core Product Idea

The platform is NOT simply an LLM chatbot or coding assistant.

The key principle is:

> AI proposes; deterministic systems verify.

The LLM is only responsible for generating a candidate repair. The platform itself controls:

* CI execution
* log collection
* log parsing
* error normalization
* finite-state pipeline tracking
* failure classification
* root-cause analysis
* confidence scoring
* repair strategy selection
* patch application
* Docker verification
* test execution
* security checks
* retry decisions
* repair acceptance/rejection
* Git branch creation
* commit creation
* pull request creation

The LLM must NEVER control the workflow or execute arbitrary shell commands.

## 3. Primary User Flow

The application must follow this flow:

1. User opens the web application.
2. User clicks "Connect GitHub".
3. User authenticates using GitHub OAuth.
4. Application retrieves the user's accessible repositories.
5. User selects a repository.
6. Application retrieves available branches.
7. User selects a branch.
8. Application creates an isolated workspace/copy.
9. Platform runs the project's CI/build/test process.
10. If the pipeline succeeds, display successful pipeline status.
11. If the pipeline fails, collect the logs.
12. Custom Log Parser analyzes the logs.
13. Regex extraction identifies important error patterns.
14. FSM identifies the pipeline stage where the failure occurred.
15. Error Normalizer converts raw errors into normalized failure information.
16. Root Cause Engine determines the likely root cause.
17. Confidence Calculator calculates confidence.
18. Repair Planner selects a repair strategy.
19. LLM Repair Agent generates a structured candidate patch.
20. Patch is applied only to the isolated workspace.
21. Docker Sandbox verifies the modified project.
22. Build, tests and security checks are executed.
23. Decision Engine evaluates the result.
24. If verification fails, reject the patch and retry with a different repair attempt, up to a configurable maximum.
25. If verification succeeds, create a repair branch.
26. Commit the verified repair.
27. Create a GitHub Pull Request.
28. Display the complete repair timeline and result in the dashboard.

## 4. Supported Failure Types

The initial implementation must support these normalized failure categories:

* SYNTAX_ERROR
* COMPILATION_ERROR
* DEPENDENCY_ERROR
* TEST_FAILURE
* CONFIGURATION_ERROR
* ENVIRONMENT_ERROR
* DOCKER_ERROR
* PORT_ERROR
* BUILD_COMMAND_ERROR
* UNKNOWN_ERROR

Prioritize Node.js/MERN repositories first because the project needs a reliable working demo.

Java/Maven support can be added if time permits.

## 5. Example Failures

The system should be able to demonstrate controlled failures such as:

### Dependency failure

Example:

Cannot find module 'cors'

Repair strategy:

ADD_DEPENDENCY

### Syntax failure

Example:

Unexpected token

Repair strategy:

FIX_SYNTAX

### Test failure

Example:

Expected 200 but received 500

Repair strategy:

FIX_IMPLEMENTATION

### Configuration failure

Example:

Required environment variable is missing.

Repair strategy:

FIX_CONFIGURATION

### Port failure

Example:

EADDRINUSE

Repair strategy:

FIX_PORT

### Docker failure

Example:

Docker build fails because of an incorrect Dockerfile instruction.

Repair strategy:

FIX_DOCKERFILE

### Build command failure

Example:

npm run build fails because the required script is missing.

Repair strategy:

FIX_BUILD_COMMAND

## 6. Controlled Failure Lab

The project must include a Failure Lab.

The Failure Lab intentionally introduces predefined failures into isolated copies/branches of a working demonstration application.

Purpose:

* provide reproducible demonstrations
* guarantee that the CI pipeline has failures to repair
* evaluate different repair strategies
* avoid depending on random real-world failures

The original repository must never be intentionally corrupted.

Example:

Working demo application
↓
Failure Lab
↓
Inject dependency/syntax/test/docker/configuration failure
↓
Run CI
↓
Self-Healing Platform
↓
Diagnose
↓
Repair
↓
Verify
↓
Create PR

## 7. Architecture

Use this architecture:

GitHub OAuth
↓
Repository Selection
↓
Branch Selection
↓
Isolated Workspace
↓
CI Executor
↓
Log Collector
↓
Custom Log Parser
↓
Regex Extractor
↓
Finite State Machine
↓
Error Normalizer
↓
Root Cause Engine
↓
Confidence Calculator
↓
Repair Planner
↓
LLM Repair Agent
↓
Patch Applier
↓
Docker Sandbox
↓
Build + Test + Security
↓
Decision Engine
↓
┌───────────────┐
│               │
FAIL            PASS
│               │
Retry          Accept
│               │
└──────→       Git Branch
↓
Commit
↓
GitHub PR
↓
Dashboard

## 8. Custom Algorithms

The project must visibly contain custom algorithmic components.

Do not hide all important logic inside an LLM or third-party library.

### Log Parser

Implement custom:

* RegexExtractor
* LogStateMachine
* ErrorNormalizer
* ParsedError

### Finite State Machine

Use states such as:

START
INSTALLING
COMPILING
TESTING
BUILDING
DOCKERIZING
FAILED
SUCCESS

The FSM should determine the pipeline stage associated with a failure.

### Root Cause Engine

Implement:

* RuleEngine
* FailureClassifier
* ConfidenceCalculator
* RootCause

The engine should combine:

* error pattern
* pipeline stage
* stack trace/context
* known failure rules

### Confidence Score

Use an explainable weighted model.

Example:

Confidence =
0.40 × pattern match

* 0.25 × build-stage match
* 0.20 × contextual evidence
* 0.15 × historical evidence

The exact values may be adjusted during implementation.

The UI should show why a confidence score was produced.

## 9. Repair Planner

The Repair Planner maps normalized failure types to repair strategies.

Example:

DEPENDENCY_ERROR → ADD_DEPENDENCY

SYNTAX_ERROR → FIX_SYNTAX

TEST_FAILURE → FIX_IMPLEMENTATION

CONFIGURATION_ERROR → FIX_CONFIGURATION

DOCKER_ERROR → FIX_DOCKERFILE

BUILD_COMMAND_ERROR → FIX_BUILD_COMMAND

The planner must produce a structured RepairPlan.

## 10. LLM Repair Agent

The LLM must return a structured repair proposal.

It should contain:

* target file
* explanation
* original code region
* replacement code
* repair strategy
* reasoning summary
* confidence

Do not allow the LLM to return arbitrary shell commands for execution.

The backend must validate the generated patch before applying it.

The application should be model-agnostic.

Do not tightly couple the architecture to one specific LLM provider.

## 11. Patch Verification

Every candidate patch must be applied to an isolated workspace.

Never directly modify the user's original repository before verification.

The verification process should include:

1. dependency installation
2. compilation/build
3. automated tests
4. Docker build
5. application startup check where possible
6. security checks

A patch is accepted only if the verification policy passes.

## 12. Retry Logic

If a generated patch fails verification:

1. record the failure
2. reject the candidate patch
3. collect new verification evidence
4. generate another repair attempt
5. verify again

Use a maximum retry count such as 2 or 3.

Do not create a GitHub PR for an unverified patch.

The dashboard must clearly show rejected repair attempts.

## 13. Important Demo

The strongest demonstration should intentionally produce:

Failure
↓
AI-generated incorrect repair
↓
Docker/test verification fails
↓
Repair rejected
↓
Second repair generated
↓
Docker verification succeeds
↓
Tests pass
↓
Repair accepted
↓
GitHub PR created

This demonstrates that the system does not blindly trust AI-generated code.

## 14. Dashboard

Create a professional developer-tool dashboard.

It should show:

* GitHub connection status
* selected repository
* selected branch
* pipeline status
* current pipeline stage
* failure type
* root cause
* confidence score
* repair strategy
* repair attempts
* Docker verification
* test results
* security results
* final decision
* GitHub PR status

Use a real-time-looking timeline.

Example:

PIPELINE #42

✓ Repository connected
✓ Source cloned
✓ Dependencies installed
✗ Build failed

18:42:03  Log collection
18:42:04  Regex extraction
18:42:04  FSM → BUILDING
18:42:05  Error → DEPENDENCY_ERROR
18:42:05  Root cause identified
18:42:06  Confidence → 93%
18:42:07  Strategy → ADD_DEPENDENCY
18:42:10  AI patch generated
18:42:11  Docker verification started
18:42:18  Tests passed
18:42:19  Security checks passed
18:42:20  Repair accepted
18:42:21  Pull request created

## 15. Technology Stack

Backend:

* Java 21
* Spring Boot
* Maven

Frontend:

* React
* Vite
* JavaScript
* CSS

Infrastructure:

* Docker
* Git
* GitHub

Database:

* PostgreSQL only if required and time permits

AI:

* Model-agnostic LLM service

Testing:

* JUnit
* Spring Boot Test
* frontend tests where useful

## 16. Project Structure

Use a clean monorepo:

self-healing-cicd/
│
├── backend/
│   └── src/
│
├── frontend/
│   └── src/
│
├── demo-app/
│
├── docker/
│
├── tests/
│
├── docs/
│
├── PROJECT_CONTEXT.md
├── README.md
└── .gitignore

Backend packages should be organized logically:

controller/
service/
model/
parser/
rca/
repair/
docker/
github/
ai/
security/
config/

## 17. Security Requirements

Important:

* Never expose GitHub OAuth tokens to the frontend unnecessarily.
* Never print tokens/secrets in logs.
* Never execute arbitrary shell commands generated by the LLM.
* Run repair validation in an isolated workspace/container.
* Do not modify the original branch before verification.
* Limit retry attempts.
* Validate patch targets.
* Prevent path traversal.
* Keep secrets in environment variables.
* Use least-privilege GitHub permissions where possible.

## 18. Engineering Requirements

Prefer simple, understandable implementations.

Do NOT add unnecessary:

* Kubernetes
* microservices
* Kafka
* Redis
* vector databases
* RAG
* complex agent frameworks
* unnecessary cloud services

The priority is:

1. End-to-end functionality
2. Reliable demonstration
3. Custom algorithms
4. Clean UI
5. Testing
6. Documentation
7. Advanced features only if time remains

The project must be runnable locally on Windows.

## 19. Development Rule

Implement the project milestone-by-milestone.

Do NOT attempt to generate the entire project at once.

After every milestone:

1. compile backend
2. run backend tests
3. build frontend
4. fix errors
5. verify functionality
6. only then continue

Never make unrelated changes.

## 20. Five-Day Priority

Day 1:

* project foundation
* Spring Boot backend
* React frontend
* GitHub OAuth
* repository selection
* branch selection

Day 2:

* CI execution
* log collection
* Regex parser
* FSM
* error normalization
* Root Cause Engine
* confidence scoring

Day 3:

* Repair Planner
* LLM integration
* structured patch generation
* patch application
* Docker verification

Day 4:

* retry loop
* decision engine
* Git branch
* commit
* GitHub PR
* security checks

Day 5:

* dashboard
* Failure Lab
* end-to-end testing
* documentation
* demo preparation
* viva preparation

## 21. Non-Negotiable Principle

The system must demonstrate:

> AI proposes; deterministic systems verify.

The LLM is not the system.

The self-healing platform is the system.
