// RuStore Public API. No npm dependencies; credentials are supplied only through the environment.
import { createPrivateKey, sign } from 'node:crypto';
import { readFileSync, appendFileSync } from 'node:fs';
import { basename } from 'node:path';
import { parseArgs } from 'node:util';

const base = 'https://public-api-m.rustore.ru';
const sensitive = [];
let token;
let tokenExpires = 0;

function required(name) {
  const value = process.env[name]?.trim();
  if (!value) throw new Error(`Configure GitHub secret ${name} before enabling RuStore publication.`);
  sensitive.push(value);
  return value;
}

function mask(value) {
  if (process.env.GITHUB_ACTIONS) console.log(`::add-mask::${value}`);
  sensitive.push(value);
}

async function request(path, { method = 'GET', json, form, authenticated = true } = {}) {
  if (authenticated) await authenticate();
  const headers = { Accept: 'application/json' };
  if (authenticated) headers['Public-Token'] = token;
  if (json !== undefined) headers['Content-Type'] = 'application/json';
  const response = await fetch(base + path, {
    method, headers, redirect: 'error', signal: AbortSignal.timeout(120_000),
    body: form ?? (json === undefined ? undefined : JSON.stringify(json)),
  });
  let result;
  try { result = await response.json(); }
  catch { throw new Error(`RuStore ${method} ${path}: HTTP ${response.status}, invalid JSON response.`); }
  if (!response.ok || result.code !== 'OK') {
    throw new Error(`RuStore ${method} ${path}: HTTP ${response.status}, ${String(result.message ?? result.code).slice(0, 700)}`);
  }
  return result.body ?? result.content;
}

async function authenticate() {
  if (token && Date.now() < tokenExpires) return;
  const keyId = required('RUSTORE_KEY_ID');
  const encoded = required('RUSTORE_PRIVATE_KEY');
  const key = encoded.includes('-----BEGIN') ? createPrivateKey(encoded.replaceAll('\\n', '\n'))
    : createPrivateKey({ key: Buffer.from(encoded.replace(/\s/g, ''), 'base64'), format: 'der', type: 'pkcs8' });
  const timestamp = new Date().toISOString();
  const signature = sign('RSA-SHA512', Buffer.from(keyId + timestamp), key).toString('base64');
  mask(signature);
  const body = await request('/public/auth/', {
    method: 'POST', authenticated: false, json: { keyId, timestamp, signature },
  });
  if (!body?.jwe || !Number.isFinite(Number(body.ttl))) throw new Error('RuStore returned an invalid authorization token.');
  token = body.jwe;
  mask(token);
  tokenExpires = Date.now() + Math.max(1, Number(body.ttl) - 60) * 1000;
}

function summary(text) {
  console.log(text);
  if (process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY, text + '\n');
}

async function main() {
  const { values } = parseArgs({ options: {
    apk: { type: 'string' }, metadata: { type: 'string' }, notes: { type: 'string' },
  } });
  if (!values.apk || !values.metadata || !values.notes) throw new Error('Required: --apk, --metadata, --notes.');
  const packageName = process.env.RUSTORE_PACKAGE_NAME || 'com.example.pocom5';
  if (!/^[a-zA-Z][\w]*(?:\.[a-zA-Z][\w]*)+$/.test(packageName)) throw new Error('Invalid RUSTORE_PACKAGE_NAME.');
  const metadata = JSON.parse(readFileSync(values.metadata, 'utf8'));
  if (metadata.applicationId !== packageName) throw new Error('APK metadata does not match the configured RuStore package.');
  const variant = metadata.elements?.[0];
  if (metadata.variantName !== 'release' || metadata.elements?.length !== 1 || !Number.isSafeInteger(variant?.versionCode)) {
    throw new Error('Expected metadata for exactly one signed release APK.');
  }
  if (basename(values.apk) !== variant.outputFile) throw new Error('APK filename does not match the build metadata.');
  const whatsNew = readFileSync(values.notes, 'utf8').trim();
  if (!whatsNew || [...whatsNew].length > 5000) throw new Error('RuStore release notes must contain 1–5000 characters.');
  const bytes = readFileSync(values.apk);
  if (!values.apk.endsWith('.apk') || bytes.length === 0) throw new Error('Missing APK file.');
  const path = `/public/v1/application/${encodeURIComponent(packageName)}/version`;
  const versions = [];
  for (let page = 0; ; page++) {
    const body = await request(`${path}?page=${page}&size=100`);
    if (!Array.isArray(body?.content)) throw new Error('RuStore returned an invalid version list.');
    versions.push(...body.content);
    if (page + 1 >= Number(body.totalPages ?? 1)) break;
    if (page >= 999) throw new Error('Too many version pages.');
  }
  const target = versions.find(row => Number(row.versionCode) === variant.versionCode);
  const submitted = new Set(['ACTIVE', 'PARTIAL_ACTIVE', 'TAKEN_FOR_MODERATION', 'MODERATION', 'AUTO_CHECK']);
  if (target && submitted.has(target.versionStatus)) {
    summary(`RuStore: ${variant.versionName} already exists with status ${target.versionStatus}. Nothing uploaded.`);
    return;
  }
  if (!versions.some(row => ['ACTIVE', 'PARTIAL_ACTIVE'].includes(row.versionStatus))) {
    throw new Error('RuStore requires an active version first. Publish the initial version in RuStore Console; see docs/RuStore.md.');
  }
  // Creating a new draft can delete an existing one. Never do this automatically.
  const unfinished = versions.find(row => ['DRAFT', 'TAKEN_FOR_MODERATION', 'MODERATION', 'AUTO_CHECK', 'READY_FOR_PUBLICATION'].includes(row.versionStatus));
  if (unfinished) throw new Error(`RuStore version ${unfinished.versionId} is ${unfinished.versionStatus}. Resolve it in Console before publishing another version.`);
  if (versions.some(row => Number(row.versionCode) >= variant.versionCode)) {
    throw new Error('This versionCode has already been used or a newer build exists in RuStore. Publish a newer commit.');
  }
  const draft = await request(path, { method: 'POST', json: { whatsNew, publishType: 'INSTANTLY' } });
  const id = typeof draft === 'object' ? draft?.versionId : draft;
  if (!/^\d+$/.test(String(id))) throw new Error('RuStore did not return a valid draft versionId.');
  summary(`RuStore draft created: ${id}, APK version ${variant.versionName}.`);
  // In case of a later failure leave the draft intact for inspection; do not erase it.
  const form = new FormData();
  form.append('file', new Blob([bytes], { type: 'application/vnd.android.package-archive' }), basename(values.apk));
  await request(`${path}/${id}/apk?isMainApk=true&servicesType=Unknown`, { method: 'POST', form });
  await request(`${path}/${id}/commit?priorityUpdate=0`, { method: 'POST' });
  summary(`RuStore: version ${id} submitted for moderation. Publication is automatic only after approval. Check https://console.rustore.ru/ for the moderation result.`);
}

main().catch(error => {
  let message = String(error.message);
  for (const value of sensitive.sort((a, b) => b.length - a.length)) message = message.split(value).join('[REDACTED]');
  console.error(message);
  process.exitCode = 1;
});
