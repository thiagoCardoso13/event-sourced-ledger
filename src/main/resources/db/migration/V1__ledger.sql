-- The source of truth. Rows are only ever inserted.
CREATE TABLE events (
    global_seq  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    stream_id   UUID        NOT NULL,
    version     INT         NOT NULL CHECK (version > 0),
    type        TEXT        NOT NULL,
    payload     JSONB       NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (stream_id, version)
);

CREATE FUNCTION reject_event_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'events are append-only';
END;
$$;

CREATE TRIGGER events_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON events
    FOR EACH STATEMENT EXECUTE FUNCTION reject_event_change();

CREATE TABLE commands (
    idempotency_key TEXT PRIMARY KEY,
    request         TEXT NOT NULL,
    position        BIGINT
);

-- Disposable cache: deleting every row only makes loading slower.
CREATE TABLE snapshots (
    stream_id UUID PRIMARY KEY,
    version   INT   NOT NULL,
    state     JSONB NOT NULL
);

-- Read model: rebuilt from the events at any time.
CREATE TABLE account_view (
    account_id UUID PRIMARY KEY,
    owner      TEXT    NOT NULL,
    balance    BIGINT  NOT NULL,
    closed     BOOLEAN NOT NULL,
    version    INT     NOT NULL
);

CREATE TABLE statement_view (
    global_seq    BIGINT PRIMARY KEY,
    account_id    UUID        NOT NULL,
    kind          TEXT        NOT NULL,
    amount        BIGINT      NOT NULL,
    balance_after BIGINT      NOT NULL,
    transfer_id   UUID,
    occurred_at   TIMESTAMPTZ NOT NULL
);
CREATE INDEX statement_by_account ON statement_view (account_id, global_seq DESC);

CREATE TABLE projection_checkpoint (
    id       INT PRIMARY KEY CHECK (id = 1),
    position BIGINT NOT NULL
);
INSERT INTO projection_checkpoint VALUES (1, 0);
