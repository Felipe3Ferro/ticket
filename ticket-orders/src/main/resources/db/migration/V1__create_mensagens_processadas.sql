CREATE TABLE mensagens_processadas (
    id UUID PRIMARY KEY,
    processado_em TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
