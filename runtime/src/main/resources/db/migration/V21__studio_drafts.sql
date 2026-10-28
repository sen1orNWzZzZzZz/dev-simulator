CREATE TABLE studio_draft (
    tenant_id UUID NOT NULL REFERENCES tenant(id),
    owner_id UUID NOT NULL REFERENCES app_user(id),
    draft_id VARCHAR(80) NOT NULL,
    revision BIGINT NOT NULL CHECK (revision > 0),
    document JSONB NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, owner_id, draft_id),
    CHECK (document->>'schemaVersion' = 'devsim.studio/v1'),
    CHECK (document->>'id' = draft_id)
);
CREATE INDEX ix_studio_draft_recent ON studio_draft(tenant_id, owner_id, updated_at DESC);
