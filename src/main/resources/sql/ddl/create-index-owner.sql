-- B-tree index on owner_id: owner-scoped stores filter every statement by owner first
CREATE INDEX IF NOT EXISTS idx_{table}_owner
ON {table} (owner_id)
