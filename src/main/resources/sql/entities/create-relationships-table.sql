CREATE TABLE IF NOT EXISTS {relationshipTable} (
    id SERIAL PRIMARY KEY,
    {ownerColumnDef}
    source_id VARCHAR(255) NOT NULL,
    target_id VARCHAR(255) NOT NULL,
    relationship_name VARCHAR(255) NOT NULL,
    properties JSONB NOT NULL DEFAULT '{}',
    UNIQUE({ownerColumn}source_id, target_id, relationship_name),
    FOREIGN KEY ({ownerColumn}source_id) REFERENCES {table}({keyColumns}) ON DELETE CASCADE,
    FOREIGN KEY ({ownerColumn}target_id) REFERENCES {table}({keyColumns}) ON DELETE CASCADE
)
