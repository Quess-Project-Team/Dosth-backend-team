// Runs this collection's exact pre-request/test scripts against the real local API.
// Node 18+ built-ins only; no token values or response bodies are printed.
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const root = path.resolve(__dirname, '..');
const folder = path.join(root, 'target', 'postman');
const env = JSON.parse(fs.readFileSync(path.join(folder, 'DOSTH-KYC.local.postman_environment.json')));
const collection = JSON.parse(fs.readFileSync(path.join(folder, 'DOSTH-Helper-KYC.local.postman_collection.json')));
const variables = new Map(env.values.map(v => [v.key, String(v.value)]));
const interpolate = text => text.replace(/\{\{([^}]+)\}\}/g, (_, key) => {
  if (!variables.has(key)) throw new Error('Missing environment variable: ' + key);
  return variables.get(key);
});
let requests = 0, assertions = 0;
(async () => {
  const base = new URL(variables.get('base_url'));
  assert(['127.0.0.1','localhost'].includes(base.hostname), 'Local API only');
  for (const group of collection.item) {
    if (process.argv.includes('--checks-only')) continue;
    if (group.name.startsWith('0 ')) continue; // Existing Admin MFA is interactive, never faked.
    for (const item of group.item) {
      const pm = {
        environment: {get: key => variables.get(key), set: (key, value) => variables.set(key, String(value))},
        test: (name, callback) => {callback(); assertions++;},
        response: null
      };
      for (const event of item.event || []) if (event.listen === 'prerequest') vm.runInNewContext(event.script.exec.join('\n'), {pm}, {timeout:1000});
      const request = item.request;
      const headers = Object.fromEntries((request.header || []).map(h => [h.key,interpolate(h.value)]));
      if (request.auth.type === 'bearer') headers.Authorization = 'Bearer ' + interpolate(request.auth.bearer.find(v => v.key === 'token').value);
      let body;
      if (request.body?.mode === 'raw') body = interpolate(request.body.raw);
      if (request.body?.mode === 'formdata') {
        body = new FormData();
        for (const field of request.body.formdata) {
          if (field.type === 'file') {
            const file = path.resolve(field.src);
            assert.equal(file, path.join(folder,'synthetic-id.png'), 'Synthetic fixture files only');
            body.append(field.key, new Blob([fs.readFileSync(file)], {type:'image/png'}), 'synthetic-id.png');
          } else body.append(field.key, interpolate(field.value));
        }
      }
      const response = await fetch(interpolate(request.url), {method:request.method,headers,body,signal:AbortSignal.timeout(15000)});
      const bytes = await response.arrayBuffer();
      const text = new TextDecoder().decode(bytes);
      pm.response = {code:response.status, json:() => JSON.parse(text), to:{have:{status:expected => assert.equal(response.status,expected,item.name)}}};
      for (const event of item.event || []) if (event.listen === 'test') vm.runInNewContext(event.script.exec.join('\n'), {pm}, {timeout:1000});
      if (request.url.endsWith('/content') && response.status === 200) {
        assert.equal(response.headers.get('cache-control'),'no-store');
        assert.equal(response.headers.get('x-content-type-options'),'nosniff');
        assert(bytes.byteLength > 0); assertions += 3;
      }
      if (response.headers.get('content-type')?.includes('json')) {
        const parsed = JSON.parse(text);
        assert(!Object.hasOwn(parsed,'object_key')); assertions++;
      }
      requests++;
      console.log('PASS ' + request.method + ' ' + item.name + ' -> ' + response.status);
    }
  }
  // Exercise the servlet parser itself; MockMvc multipart tests bypass this parsing layer.
  const huge = new FormData();
  huge.append('expected_version', variables.get('kyc_version'));
  huge.append('file',new Blob([new Uint8Array(6*1024*1024+1)]),'synthetic-too-large.png');
  const oversized = await fetch(new URL('/api/v1/helpers/me/kyc/documents/ADDRESS_PROOF',base), {
    method:'PUT',headers:{Authorization:'Bearer '+variables.get('helper_access_token')},body:huge,signal:AbortSignal.timeout(15000)
  });
  assert.equal(oversized.status,413); assertions++; requests++;
  console.log('PASS real multipart parser oversized request -> 413');
  // Preserve and verify both existing management read contracts.
  for (const route of (process.argv.includes('--kyc-only') ? ['/api/v1/admin/helpers'] : ['/api/v1/admin/helpers','/api/v1/admin/customers?page=0&size=1'])) {
    const check = await fetch(new URL(route,base), {headers:{Authorization:'Bearer '+variables.get('admin_access_token')},signal:AbortSignal.timeout(15000)});
    assert.equal(check.status,200); await check.arrayBuffer(); assertions++; requests++;
    console.log('PASS existing management read -> 200');
  }
  const unsupported = await fetch(new URL('/api/v1/helpers/me/kyc/documents/ADDRESS_PROOF',base), {
    method:'PUT',headers:{Authorization:'Bearer '+variables.get('helper_access_token'),'Content-Type':'application/json'},body:'{}',signal:AbortSignal.timeout(15000)
  });
  assert.equal(unsupported.status,415); assertions++; requests++;
  console.log('PASS unsupported upload request media type -> 415');
  const previous = path.join(folder,'previous-helper-id.txt');
  if (fs.existsSync(previous)) {
    const id = fs.readFileSync(previous,'utf8').trim(); assert(/^[1-9][0-9]*$/.test(id));
    const auth = {Authorization:'Bearer '+variables.get('admin_access_token')};
    const application = await fetch(new URL('/api/v1/admin/helpers/'+id+'/kyc',base), {headers:auth,signal:AbortSignal.timeout(15000)});
    assert.equal(application.status,200); const old = await application.json();
    const document = old.documents[0]; assert(document && document.document_id > 0);
    const retained = await fetch(new URL('/api/v1/admin/helpers/'+id+'/kyc/documents/'+document.document_id+'/content',base), {headers:auth,signal:AbortSignal.timeout(15000)});
    assert.equal(retained.status,200); assert((await retained.arrayBuffer()).byteLength > 0);
    requests += 2; assertions += 4;
    console.log('PASS previous application and verified document bytes survive API recreation');
  }
  const summary = {requests,assertions,result:'PASS',verified_at:new Date().toISOString()};
  fs.writeFileSync(path.join(root,'target',process.argv.includes('--checks-only')?'kyc-runtime-checks.json':'kyc-live-verification.json'),JSON.stringify(summary,null,2));
  console.log(JSON.stringify(summary));
})().catch(error => {console.error('FAIL local KYC collection: ' + error.message);process.exitCode=1;});
