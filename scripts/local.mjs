import { randomBytes } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';

const root = fileURLToPath(new URL('../', import.meta.url));
const mode = process.argv[2] ?? 'dev';
if (!['dev', 'db', 'stop'].includes(mode)) throw Error('Use dev, db or stop');
if (process.env.RAILWAY_PROJECT_ID || process.env.DOCKER_HOST || process.env.DOCKER_CONTEXT)
  throw Error('Use a local Docker engine for development.');
const key = resolve(root, '.hisabo-local-password');
if (!existsSync(key)) {
  if (mode === 'stop') throw Error('Missing local password file');
  writeFileSync(key, randomBytes(32).toString('hex'), {flag:'wx',mode:0o600});
}
const password = readFileSync(key,'utf8').trim();
if (!/^[a-f0-9]{64}$/.test(password)) throw Error('Invalid local password file');
function compose(...args) {
  const result = spawnSync('docker',['compose','-f','compose.yaml',...args],{
    cwd: root, stdio:'inherit', env:{...process.env,HISABO_LOCAL_PASSWORD:password}
  });
  if (result.error) throw result.error;
  if (result.status !== 0) process.exit(result.status ?? 1);
}
if (mode === 'stop') {
  compose('stop','db');
} else {
  compose('up','-d','--wait','db');
  compose('run','--rm','--no-deps','migrate');
  compose('exec','-T','db','psql','-X','-U','hisabo_owner','-d','hisabo_local','-v','ON_ERROR_STOP=1','-f','/check.sql');
  console.log('PostgreSQL ready. The web app still uses local XML.');
  if (mode === 'dev') {
    const cwd = resolve(root,process.env.HISABO_FRONTEND_DIR || '../hisabo-frontend');
    const app = spawnSync(process.execPath,['scripts/dev-all.mjs'],{
      cwd,stdio:'inherit',env:{...process.env,LEDGER_BACKEND_DIR:root,SPRING_PROFILES_ACTIVE:'local',SERVER_ADDRESS:'127.0.0.1'}
    });
    if (app.error) throw app.error;
    process.exitCode = app.status ?? 1;
  }
}
