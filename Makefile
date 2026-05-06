.PHONY: help infra-up infra-down catalog-dev orders-dev catalog-test orders-test test-all clean

help:
	@echo "Infra (docker compose):"
	@echo "  make infra-up      - Sobe Postgres (catalog e orders), Redis, Kafka, Prometheus e Grafana"
	@echo "  make infra-down    - Derruba a infra (os volumes são mantidos)"
	@echo ""
	@echo "Serviços:"
	@echo "  make catalog-dev   - Roda o ticket-catalog (porta 8081)"
	@echo "  make orders-dev    - Roda o ticket-orders (porta 8082)"
	@echo ""
	@echo "Testes:"
	@echo "  make catalog-test  - Testes do ticket-catalog"
	@echo "  make orders-test   - Testes do ticket-orders"
	@echo "  make test-all      - Testes de todos os serviços"
	@echo ""
	@echo "  make clean         - Limpa os artefatos de build de todos os serviços"

infra-up:
	docker compose up -d

infra-down:
	docker compose down

catalog-dev:
	cd ticket-catalog && ./gradlew bootRun

orders-dev:
	cd ticket-orders && ./gradlew bootRun

catalog-test:
	cd ticket-catalog && ./gradlew test

orders-test:
	cd ticket-orders && ./gradlew test

test-all: catalog-test orders-test

clean:
	cd ticket-catalog && ./gradlew clean
	cd ticket-orders && ./gradlew clean

.DEFAULT_GOAL := help
