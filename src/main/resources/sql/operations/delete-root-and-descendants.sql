-- Delete all descendants using recursive CTE (includes root and all children)
WITH RECURSIVE descendants AS (
    SELECT id FROM {table} WHERE {writeOwnerPredicate} AND id = :rootId
    UNION ALL
    SELECT ce.id FROM {table} ce
    INNER JOIN descendants d ON ce.parent_id = d.id
    WHERE {writeOwnerPredicate:ce}
)
DELETE FROM {table}
WHERE {writeOwnerPredicate}
    AND id IN (SELECT id FROM descendants)
