# meterflow — one-command developer workflow.
# Requires: Docker + Compose, Java 21, Maven 3.9+, Node 20+.
# Local-only: `docker compose` is the demo path; there is no live deployment.
# Every target delegates to the real command — this file adds no behaviour.
# See CONTRIBUTING.md for the branching and CI rules.
# Demo data is seeded by Flyway (V1) — there is no separate seed step.

.PHONY: up up-ui down logs demo test test-integration lint format test-frontend reconcile clean help

help: ## Show this help
	@grep -E '^[a-z-]+:.*?## ' $(MAKEFILE_LIST) | sort | awk 'BEGIN {FS = ":.*?## "}; {printf "  %-16s %s\n", $$1, $$2}'

up: ## Start Postgres, Kafka, Redis, app, Prometheus, Grafana
	docker compose up --build -d

up-ui: ## Start everything plus the Next.js dashboard (http://localhost:3001)
	docker compose --profile ui up --build -d

down: ## Stop the stack (keeps data volumes)
	docker compose down

logs: ## Follow the app logs
	docker compose logs -f app

demo: ## Replay synthetic events, incl. a deliberate duplicate (http://localhost:8080)
	./scripts/demo.sh

reconcile: ## Re-derive aggregates from raw events + check balances (expected: zero rows)
	psql "postgresql://meterflow:meterflow@localhost:5432/meterflow" -f scripts/reconcile.sql

test: ## Backend unit tests + coverage report (JaCoCo)
	./mvnw -B clean verify

test-integration: ## Integration tests (Testcontainers; needs Docker)
	./mvnw -B verify -Pintegration

lint: ## Format check (Java) — fails on drift; fix with `make format`
	./mvnw -B spotless:check

format: ## Apply formatting (Java + frontend)
	./mvnw -B spotless:apply
	cd frontend && npm run format

test-frontend: ## Frontend lint, format check, typecheck, tests
	cd frontend && npm run lint && npm run format:check && npm run typecheck && npm test

clean: ## Stop the stack and remove build output
	docker compose down
	./mvnw -B clean
	rm -rf frontend/.next
