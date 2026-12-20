-- B-tree index on owner_id for owner-scoped entity repositories
CREATE INDEX IF NOT EXISTS idx_{table}_owner ON {table} (owner_id)
