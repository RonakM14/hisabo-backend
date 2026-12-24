CREATE ROLE hisabo_api NOLOGIN NOSUPERUSER NOBYPASSRLS;
CREATE SCHEMA hisabo;
REVOKE ALL ON SCHEMA hisabo FROM PUBLIC;
GRANT USAGE ON SCHEMA hisabo TO hisabo_api;
CREATE TABLE hisabo.users (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 issuer text NOT NULL CHECK (issuer <> ''),
 subject text NOT NULL CHECK (subject <> ''),
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(issuer,subject)
);
CREATE FUNCTION hisabo.actor() RETURNS uuid LANGUAGE sql STABLE AS
$$ SELECT nullif(current_setting('hisabo.actor', true),'')::uuid $$;

CREATE TABLE hisabo.profiles (
 owner_id uuid NOT NULL DEFAULT hisabo.actor() REFERENCES hisabo.users ON DELETE CASCADE,
 id uuid NOT NULL DEFAULT gen_random_uuid(),
 label text NOT NULL CHECK (length(trim(label)) BETWEEN 1 AND 60),
 PRIMARY KEY(owner_id,id)
);
CREATE UNIQUE INDEX profile_name ON hisabo.profiles(owner_id,lower(trim(label)));
CREATE TABLE hisabo.ledgers (
 owner_id uuid NOT NULL DEFAULT hisabo.actor(),
 profile_id uuid NOT NULL,
 yr int NOT NULL CHECK(yr BETWEEN 1 AND 9999),
 revision bigint NOT NULL DEFAULT 0 CHECK(revision>=0),
 currency text NOT NULL DEFAULT 'USD' CHECK(currency='USD'),
 demo boolean NOT NULL DEFAULT false,
 PRIMARY KEY(owner_id,profile_id,yr),
 FOREIGN KEY(owner_id,profile_id) REFERENCES hisabo.profiles ON DELETE CASCADE
);
CREATE TABLE hisabo.transactions (
 owner_id uuid NOT NULL DEFAULT hisabo.actor(),
 profile_id uuid NOT NULL,
 yr int NOT NULL,
 id uuid NOT NULL DEFAULT gen_random_uuid(),
 kind text NOT NULL CHECK(kind IN ('EXPENSE','INCOME')),
 category text NOT NULL,
 account text NOT NULL,
 posted_on date NOT NULL CHECK(extract(year FROM posted_on)=yr),
 cents bigint NOT NULL CHECK(cents BETWEEN -1000000000 AND 1000000000 AND cents <> 0 AND (kind='EXPENSE' OR cents>0)),
 description text NOT NULL DEFAULT '',
 notes text NOT NULL DEFAULT '',
 tags text NOT NULL DEFAULT '',
 reviewed boolean NOT NULL DEFAULT false,
 deleted boolean NOT NULL DEFAULT false,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(owner_id,profile_id,yr,id),
 FOREIGN KEY(owner_id,profile_id,yr) REFERENCES hisabo.ledgers ON DELETE CASCADE
);
CREATE INDEX ledger_history ON hisabo.transactions(owner_id,profile_id,yr,posted_on DESC,id);
CREATE TABLE hisabo.months (
 owner_id uuid NOT NULL DEFAULT hisabo.actor(),
 profile_id uuid NOT NULL,
 yr int NOT NULL,
 month_no smallint NOT NULL CHECK(month_no BETWEEN 1 AND 12),
 budget_origin text NOT NULL DEFAULT 'UNSET' CHECK(budget_origin IN ('UNSET','MANUAL','CARRIED')),
 budget_source text,
 PRIMARY KEY(owner_id,profile_id,yr,month_no),
 FOREIGN KEY(owner_id,profile_id,yr) REFERENCES hisabo.ledgers ON DELETE CASCADE
);
CREATE TABLE hisabo.budgets (
 owner_id uuid NOT NULL DEFAULT hisabo.actor(),
 profile_id uuid NOT NULL,
 yr int NOT NULL,
 month_no smallint NOT NULL CHECK(month_no BETWEEN 1 AND 12),
 category text NOT NULL,
 limit_cents bigint NOT NULL CHECK(limit_cents BETWEEN 0 AND 1000000000),
 PRIMARY KEY(owner_id,profile_id,yr,month_no,category),
 FOREIGN KEY(owner_id,profile_id,yr) REFERENCES hisabo.ledgers ON DELETE CASCADE
);
DO $policies$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['profiles','ledgers','months','transactions','budgets'] LOOP
  EXECUTE format('ALTER TABLE hisabo.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE hisabo.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY personal ON hisabo.%I TO hisabo_api
   USING (owner_id=hisabo.actor()) WITH CHECK (owner_id=hisabo.actor())',t);
  EXECUTE format('GRANT SELECT, INSERT ON hisabo.%I TO hisabo_api',t);
 END LOOP;
END $policies$;
GRANT UPDATE(label) ON hisabo.profiles TO hisabo_api;
GRANT UPDATE(revision) ON hisabo.ledgers TO hisabo_api;
GRANT UPDATE(posted_on,cents,description,notes,tags,reviewed,deleted,kind,account,category,updated_at), DELETE ON hisabo.transactions TO hisabo_api;
GRANT UPDATE(budget_origin,budget_source) ON hisabo.months TO hisabo_api;
GRANT UPDATE(limit_cents), DELETE ON hisabo.budgets TO hisabo_api;

