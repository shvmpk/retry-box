CREATE INDEX ix_outbox_published_retention
    ON outbox_events (published_at)
    WHERE published_at IS NOT NULL;
