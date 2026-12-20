CREATE TABLE IF NOT EXISTS {table} (
    {ownerColumnDef}
    id VARCHAR(255) NOT NULL,
    name TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    uri TEXT,
    labels TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[],
    properties JSONB NOT NULL DEFAULT '{}',
    metadata JSONB NOT NULL DEFAULT '{}',
    context_id VARCHAR(255),
    embedding vector({embeddingDimension}),
    PRIMARY KEY ({keyColumns})
)
