-- Provision a distinct runtime login with membership in hisabo_api.
CREATE FUNCTION hisabo.resolve_user(provider text, identity_key text) RETURNS uuid
LANGUAGE sql SECURITY DEFINER SET search_path=pg_catalog AS $$
 INSERT INTO hisabo.users(issuer,subject) VALUES(provider,identity_key)
 ON CONFLICT (issuer,subject) DO UPDATE SET subject=excluded.subject RETURNING id
$$;
REVOKE ALL ON FUNCTION hisabo.resolve_user(text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION hisabo.resolve_user(text,text) TO hisabo_api;
ALTER TABLE hisabo.transactions ADD COLUMN position integer NOT NULL DEFAULT 0;
GRANT UPDATE(demo) ON hisabo.ledgers TO hisabo_api;
GRANT DELETE ON hisabo.months TO hisabo_api;
CREATE TABLE hisabo.documents (
 owner_id uuid NOT NULL DEFAULT hisabo.actor() REFERENCES hisabo.users ON DELETE CASCADE,
 path text NOT NULL,
 payload bytea NOT NULL,
 PRIMARY KEY(owner_id,path)
);
ALTER TABLE hisabo.documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE hisabo.documents FORCE ROW LEVEL SECURITY;
CREATE POLICY personal ON hisabo.documents TO hisabo_api
 USING(owner_id=hisabo.actor()) WITH CHECK(owner_id=hisabo.actor());
GRANT SELECT, INSERT, UPDATE(payload) ON hisabo.documents TO hisabo_api;
-- Preserve the sub-microsecond part of Java Instants on XML round trips.
ALTER TABLE hisabo.transactions ADD COLUMN created_ns int NOT NULL DEFAULT 0,
 ADD COLUMN updated_ns int NOT NULL DEFAULT 0;
