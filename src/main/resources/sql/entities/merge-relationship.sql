INSERT INTO {relationshipTable} ({ownerColumn}source_id, target_id, relationship_name, properties)
VALUES ({ownerValue}:sourceId, :targetId, :relationshipName, :properties::jsonb)
ON CONFLICT ({ownerColumn}source_id, target_id, relationship_name) DO UPDATE SET
    properties = EXCLUDED.properties
