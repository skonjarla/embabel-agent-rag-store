INSERT INTO {relationshipTable} ({ownerColumn}source_id, target_id, relationship_name, properties)
VALUES ({ownerValue}:sourceId, :targetId, :relationshipName, :properties::jsonb)
