.PHONY: dev test watch rebuild help

help:
	@echo "Available targets:"
	@echo "  make dev       - Run the application (bootRun)"
	@echo "  make test      - Run tests"
	@echo "  make watch     - Watch for changes and rebuild continuously"
	@echo "  make rebuild   - Clean build and run the application"
	@echo "  make clean     - Clean build artifacts"

dev:
	./gradlew bootRun

test:
	./gradlew test

watch:
	@echo "Watching for changes and rebuilding..."
	@while true; do \
		inotifywait -r -e modify src/ build.gradle && \
		./gradlew build --quiet && \
		echo "✓ Build successful at $$(date '+%H:%M:%S')"; \
	done

rebuild: clean
	./gradlew build
	./gradlew bootRun

clean:
	./gradlew clean

.DEFAULT_GOAL := help
