-- Run as local database owner. All test data is rolled back.
BEGIN;
WITH a AS (INSERT INTO hisabo.users(issuer,subject) VALUES ('check',gen_random_uuid()) RETURNING id)
SELECT set_config('hisabo.actor',id::text,true) FROM a;
WITH b AS (INSERT INTO hisabo.users(issuer,subject) VALUES ('check',gen_random_uuid()) RETURNING id)
SELECT set_config('hisabo.second',id::text,true) FROM b;
SET LOCAL ROLE hisabo_api;
DO $test$
DECLARE p uuid; spent bigint;
BEGIN
 INSERT INTO hisabo.profiles(label) VALUES ('Personal') RETURNING id INTO p;
 INSERT INTO hisabo.ledgers(profile_id,yr) VALUES(p,2026);
 INSERT INTO hisabo.transactions(profile_id,yr,kind,category,account,posted_on,cents)
 VALUES (p,2026,'EXPENSE','FOOD','CHECKING','2026-01-01',10000),
        (p,2026,'EXPENSE','FOOD','CHECKING','2026-01-02',-600);
 SELECT sum(cents) INTO spent FROM hisabo.transactions;
 IF spent IS DISTINCT FROM 9400 THEN RAISE EXCEPTION 'Refund total mismatch'; END IF;
 PERFORM set_config('hisabo.actor',current_setting('hisabo.second'),true);
 IF EXISTS(SELECT FROM hisabo.transactions) THEN RAISE EXCEPTION 'Cross-owner read'; END IF;
 UPDATE hisabo.transactions SET cents=1 WHERE profile_id=p;
 IF FOUND THEN RAISE EXCEPTION 'Cross-owner write'; END IF;
 BEGIN
   INSERT INTO hisabo.ledgers(profile_id,yr) VALUES(p,2027);
   RAISE EXCEPTION 'Foreign profile accepted';
 EXCEPTION WHEN foreign_key_violation THEN NULL;
 END;
END $test$;
ROLLBACK;
