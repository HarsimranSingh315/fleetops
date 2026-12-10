# FleetOps developer commands (FND-24). Run `make` or `make help` to list them.
# Works on macOS (Apple Silicon and Intel) and Linux.

SHELL := /bin/bash
.DEFAULT_GOAL := help

COMPOSE := docker compose -f infrastructure/local/compose.yaml --env-file .env

# Local settings come from .env (ignored by Git). Values typed in the shell win over .env.
LOAD_ENV := source scripts/load-env.sh &&

# Use Java 21 even when a newer Java is the default (common with Homebrew on macOS).
JAVA21_HOME := $(shell /usr/libexec/java_home -v 21 2>/dev/null)
ifneq ($(JAVA21_HOME),)
  export JAVA_HOME := $(JAVA21_HOME)
endif

.PHONY: help doctor env up down logs api web test check db-reset require-env

help: ## List the commands
	@grep -E '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*## "} {printf "  make %-9s %s\n", $$1, $$2}'

doctor: ## Check that the required tools are installed and running
	@bash scripts/check-prereqs.sh

env: ## Create .env from .env.example (keeps an existing .env)
	@if [ -f .env ]; then echo ".env already exists; leaving it unchanged."; \
	else cp .env.example .env && echo "Created .env. Change the passwords in it to your own values."; fi

up: require-env ## Start PostgreSQL, Mailpit and ClamAV, wait until healthy, and create the database roles
	$(COMPOSE) up --detach --wait
	@$(LOAD_ENV) bash scripts/db-roles.sh
	@echo "PostgreSQL: localhost:5432   Mailpit (email viewer): http://localhost:8025   ClamAV: localhost:3310"

down: ## Stop the Docker services (data is kept)
	$(COMPOSE) down

logs: ## Follow the Docker service logs
	$(COMPOSE) logs --follow

api: require-env ## Run the API on http://localhost:8080 with hot reload (needs make up)
	@(exec 3<>/dev/tcp/127.0.0.1/5432) 2>/dev/null || { echo "The database isn't running. Run: make up   (then make api again)"; exit 1; }
	$(LOAD_ENV) cd services/api && ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=dev

web: require-env ## Run the web app on http://localhost:3000 (needs make api)
	@(exec 3<>/dev/tcp/127.0.0.1/8080) 2>/dev/null || echo "Note: the API isn't running yet, so the status page will say 'Down'. Start it with make api in another tab."
	$(LOAD_ENV) cd apps/web && { [ node_modules/.package-lock.json -nt package-lock.json ] || npm ci; } && npm run dev

test: ## Run backend tests (Testcontainers) and web lint, types and build
	cd services/api && ./mvnw -B -ntp verify
	cd apps/web && { [ node_modules/.package-lock.json -nt package-lock.json ] || npm ci; } && npm run lint && npm run typecheck && npm test && npm run build

check: test ## Everything CI checks that can run locally (tests + traceability)
	python3 -m unittest discover -s scripts
	python3 scripts/check_traceability.py

db-reset: require-env ## Delete and recreate the LOCAL database (asks you to type "reset")
	@$(LOAD_ENV) bash scripts/db-reset.sh

require-env:
	@[ -f .env ] || { echo "No .env file yet. Run: make env"; exit 1; }
