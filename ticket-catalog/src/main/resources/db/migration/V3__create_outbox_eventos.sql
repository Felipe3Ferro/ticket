CREATE TABLE outbox_eventos (
    id UUID PRIMARY KEY,
    topico VARCHAR(255) NOT NULL,
    payload JSONB NOT NULL,
    criado_em TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    enviado_em TIMESTAMP
);

CREATE INDEX idx_outbox_eventos_pendentes
ON outbox_eventos (criado_em)
WHERE enviado_em IS NULL;
