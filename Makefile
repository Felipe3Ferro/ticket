.PHONY: help infra-up infra-down catalog-dev orders-dev catalog-test orders-test test-all format format-check clean

# Cores ANSI (printf interpreta os escapes de forma portável; echo não)
RESET  := \033[0m
BOLD   := \033[1m
RED    := \033[31m
GREEN  := \033[32m
YELLOW := \033[33m
BLUE   := \033[34m
CYAN   := \033[36m

# Uso: $(call step,mensagem) e $(call ok,mensagem)
step = @printf "$(BOLD)$(BLUE)▶ %s$(RESET)\n" "$(1)"
ok   = @printf "$(BOLD)$(GREEN)✔ %s$(RESET)\n" "$(1)"

help:
	@printf "$(BOLD)$(YELLOW)Infra (docker compose):$(RESET)\n"
	@printf "  $(CYAN)make infra-up$(RESET)      - Sobe Postgres (catalog e orders), Redis, Kafka, Prometheus e Grafana\n"
	@printf "  $(CYAN)make infra-down$(RESET)    - Derruba a infra $(RED)(os volumes são mantidos)$(RESET)\n"
	@printf "\n"
	@printf "$(BOLD)$(YELLOW)Serviços:$(RESET)\n"
	@printf "  $(CYAN)make catalog-dev$(RESET)   - Roda o ticket-catalog (porta 8081)\n"
	@printf "  $(CYAN)make orders-dev$(RESET)    - Roda o ticket-orders (porta 8082)\n"
	@printf "\n"
	@printf "$(BOLD)$(YELLOW)Testes:$(RESET)\n"
	@printf "  $(CYAN)make catalog-test$(RESET)  - Testes do ticket-catalog\n"
	@printf "  $(CYAN)make orders-test$(RESET)   - Testes do ticket-orders\n"
	@printf "  $(CYAN)make test-all$(RESET)      - Testes de todos os serviços\n"
	@printf "\n"
	@printf "$(BOLD)$(YELLOW)Formatação (Spotless + google-java-format):$(RESET)\n"
	@printf "  $(CYAN)make format$(RESET)        - Formata o código de todos os serviços\n"
	@printf "  $(CYAN)make format-check$(RESET)  - Só confere o formato $(RED)(falha se algum arquivo estiver fora do padrão)$(RESET)\n"
	@printf "\n"
	@printf "  $(CYAN)make clean$(RESET)         - Limpa os artefatos de build de todos os serviços\n"

infra-up:
	$(call step,Subindo a infra)
	@docker compose up -d
	$(call ok,Infra no ar)

infra-down:
	$(call step,Derrubando a infra)
	@docker compose down
	$(call ok,Infra derrubada)

catalog-dev:
	$(call step,Rodando o ticket-catalog na porta 8081)
	@cd ticket-catalog && ./gradlew bootRun

orders-dev:
	$(call step,Rodando o ticket-orders na porta 8082)
	@cd ticket-orders && ./gradlew bootRun

catalog-test:
	$(call step,Testando o ticket-catalog)
	@cd ticket-catalog && ./gradlew test
	$(call ok,Testes do ticket-catalog passaram)

orders-test:
	$(call step,Testando o ticket-orders)
	@cd ticket-orders && ./gradlew test
	$(call ok,Testes do ticket-orders passaram)

test-all: catalog-test orders-test
	$(call ok,Todos os testes passaram)

format:
	$(call step,Formatando o ticket-catalog)
	@cd ticket-catalog && ./gradlew spotlessApply -q
	$(call step,Formatando o ticket-orders)
	@cd ticket-orders && ./gradlew spotlessApply -q
	$(call ok,Código formatado)

format-check:
	$(call step,Conferindo o formato do ticket-catalog)
	@cd ticket-catalog && ./gradlew spotlessCheck -q
	$(call step,Conferindo o formato do ticket-orders)
	@cd ticket-orders && ./gradlew spotlessCheck -q
	$(call ok,Todos os arquivos estão no padrão)

clean:
	$(call step,Limpando os artefatos de build)
	@cd ticket-catalog && ./gradlew clean
	@cd ticket-orders && ./gradlew clean
	$(call ok,Build limpo)

.DEFAULT_GOAL := help
