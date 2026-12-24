\getenv runtime_password HISABO_RUNTIME_PASSWORD
SELECT 'CREATE ROLE hisabo_local_app LOGIN' WHERE NOT EXISTS
 (SELECT 1 FROM pg_roles WHERE rolname='hisabo_local_app') \gexec
ALTER ROLE hisabo_local_app PASSWORD :'runtime_password';
GRANT hisabo_api TO hisabo_local_app;
