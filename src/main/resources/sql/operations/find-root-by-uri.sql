-- Find root document by URI
SELECT id FROM {table}
WHERE {writeOwnerPredicate}
    AND uri = :uri AND 'Document' = ANY(labels)
