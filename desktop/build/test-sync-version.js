// v1.5.0 同步版本检测自动化：node build/test-sync-version.js
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
process.env.YIRI_SYNC_HTTP_PORT = process.env.YIRI_SYNC_HTTP_PORT || '47991';
process.env.YIRI_SYNC_UDP_PORT = process.env.YIRI_SYNC_UDP_PORT || '47992';
const sync = require('../sync.js');
const assert = require('assert');

function httpReq(port, p, method = 'GET', headers = {}, body = null) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, path: p, method, headers, agent: false }, (res) => {
      const chunks = [];
      res.on('data', c => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, body: Buffer.concat(chunks).toString('utf8') }));
    });
    req.on('error', reject);
    req.setTimeout(4000, () => req.destroy(new Error('timeout')));
    if (body) req.write(body);
    req.end();
  });
}
function makeData(pairCode) {
  const d = {
    settings: { sync: { enabled: true, pairCode, deviceName: '测试电脑', deviceTag: '123456', manualPeer: '' } },
    tasks: [], notes: [], sessions: [], records: [], appUsage: [], tombstones: []
  };
  sync.ensureSyncData(d);
  return d;
}
function task(uuid, title) {
  const now = Date.now();
  return {
    uuid, title, note: null, tag: null, memo_id: 0, prio: 1, start_ms: null, dur_min: 0,
    done: false, done_at: null, marked: false, rev: 1, rev_dev: 'test', flag: 0, src_id: 0,
    resched: 0, backdated: 0, in_todo: 1, tree_root: 0, is_body: 0, quad: 3,
    cycle: 0, cycle_days: null, cycle_n: 1, body_time: -1, for_day: 0,
    last_done_ms: 0, created_ms: now, updated_ms: now
  };
}
function writeJson(file, obj) { fs.writeFileSync(file, JSON.stringify(obj, null, 2), 'utf8'); }

(async () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'yiri-sync-ver-'));
  const dataFile = path.join(tmp, 'data.json');
  let data = makeData('2468');
  data.tasks.push({ id: 1, uuid: 'pc-local-1', title: '电脑已有任务', createdMs: Date.now(), updatedMs: Date.now(), rev: 1, revDev: '123456' });
  sync.ensureSyncData(data);
  writeJson(dataFile, data);
  let state = { lastSyncAt: 0, syncMark: 0, lastFullSyncAt: 0, knownPeers: [] };
  const engine = new sync.SyncEngine({
    dataDir: tmp, attachDir: tmp,
    loadData: () => JSON.parse(fs.readFileSync(dataFile, 'utf8')),
    saveMergedData: (d) => { sync.ensureSyncData(d); writeJson(dataFile, d); return d; },
    onStatus: () => {}
  });
  engine.config = { enabled: true, pairCode: '2468', deviceName: '测试电脑', deviceTag: '123456', manualPeer: '' };
  engine.running = true;
  engine.startHttp();
  await new Promise(r => setTimeout(r, 300));

  // 1) 导出元信息
  const exp = sync.exportSyncJson(engine.loadData(), 0);
  assert.strictEqual(exp.app_version, sync.APP_VERSION, '导出应带 app_version');
  assert.strictEqual(exp.sync_version, sync.SYNC_VERSION, '导出应带 sync_version');
  assert.strictEqual(exp.sync_min, sync.SYNC_MIN, '导出应带 sync_min');
  assert.ok(Array.isArray(exp.sync_features) && exp.sync_features.length >= 1, '导出应带 sync_features');
  assert.ok(Array.isArray(exp.sync_requires), '导出应带 sync_requires');
  assert.ok(sync.checkSyncCompat(sync.peerMetaFromJson(exp)).ok, '本机导出应通过自身校验');
  console.log('TEST exportMeta ' + JSON.stringify({ app_version: exp.app_version, sync_version: exp.sync_version, sync_min: exp.sync_min, features: exp.sync_features }));

  // 2) /version 端点
  let vres = await httpReq(sync.HTTP_PORT, '/version', 'GET', { 'X-Yiri-Code': '2468' });
  assert.strictEqual(vres.status, 200, '/version 应返回 200');
  const vj = JSON.parse(vres.body);
  assert.strictEqual(vj.app_version, sync.APP_VERSION);
  assert.strictEqual(vj.sync_version, sync.SYNC_VERSION);
  console.log('TEST versionEndpoint ' + JSON.stringify(vj));

  // 3) 服务端 /sync 拒绝更高版本（不合并、不回传、不改 sync 状态）
  const futurePayload = Object.assign({}, exp, {
    app_version: '9.9.9', sync_version: 9, sync_min: 9,
    sync_requires: ['future_sync_feature'],
    tasks: [task('future-task-1', '新版才有的任务')],
    sessions: [], records: [], notes: [], note_files: [], app_usage: [], tombstones: []
  });
  const futureText = JSON.stringify(futurePayload);
  let sres = await httpReq(sync.HTTP_PORT, '/sync', 'POST', {
    'Content-Type': 'application/json; charset=utf-8',
    'X-Yiri-Code': '2468',
    'X-Yiri-App-Version': '9.9.9',
    'X-Yiri-Sync-Version': '9',
    'X-Yiri-Sync-Min': '9',
    'X-Yiri-Sync-Features': 'base,future_sync_feature',
    'X-Yiri-Sync-Requires': 'future_sync_feature',
    'Content-Length': Buffer.byteLength(futureText)
  }, futureText);
  assert.strictEqual(sres.status, 409, '版本不兼容应返回 409');
  const serr = JSON.parse(sres.body);
  assert.strictEqual(serr.sync_error, 'update_required');
  assert.ok(serr.recipient_message.includes('更新') && serr.recipient_message.includes('不能同步'), '错误提示应明确不能同步、需先更新');
  await new Promise(r => setTimeout(r, 150));
  const afterBlock = engine.loadData();
  assert.ok(!afterBlock.tasks.some(t => t.uuid === 'future-task-1'), '不兼容时不应合并任务');
  assert.ok(engine.blockedMessage && engine.statusText().includes('版本不兼容'), '状态应持久显示版本不兼容');
  assert.strictEqual(engine.snapshot().warning, engine.blockedMessage, 'snapshot 应带 warning');
  console.log('TEST serverBlocked ' + JSON.stringify({ status: sres.status, error: serr.sync_error, blocked: engine.statusText(), merged: false }));

  // 4) 兼容数据（当前版本）可正常同步，并清除警告
  const curText = JSON.stringify(sync.exportSyncJson(engine.loadData(), 0));
  let okres = await httpReq(sync.HTTP_PORT, '/sync', 'POST', {
    'Content-Type': 'application/json; charset=utf-8',
    'X-Yiri-Code': '2468',
    'X-Yiri-App-Version': sync.APP_VERSION,
    'X-Yiri-Sync-Version': String(sync.SYNC_VERSION),
    'X-Yiri-Sync-Min': String(sync.SYNC_MIN),
    'X-Yiri-Sync-Features': sync.SYNC_FEATURES.join(','),
    'X-Yiri-Sync-Requires': sync.SYNC_REQUIRES.join(','),
    'Content-Length': Buffer.byteLength(curText)
  }, curText);
  assert.strictEqual(okres.status, 200, '兼容版本应正常同步');
  await new Promise(r => setTimeout(r, 100));
  assert.strictEqual(engine.blockedMessage, '', '同步成功后应清除版本警告');
  console.log('TEST serverCompatible ' + JSON.stringify({ status: okres.status, blocked: engine.blockedMessage }));

  // 5) 客户端握手：对方版本较新 → 不发送数据、不合并
  const mockPort = 47993;
  const mock = http.createServer((req, res) => {
    const p = req.url.split('?')[0];
    if (p === '/version') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ app: '一日', app_version: '9.9.9', sync_version: 9, sync_min: 9, sync_features: ['base'], sync_requires: ['future_sync_feature'] }));
      return;
    }
    mock.postSeen = true;
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(sync.exportSyncJson(makeData('2468'), 0)));
  });
  await new Promise(r => mock.listen(mockPort, '127.0.0.1', r));
  mock.postSeen = false;
  const rNew = await engine.syncWithPeer('127.0.0.1', mockPort, true);
  assert.strictEqual(rNew.ok, false);
  assert.strictEqual(rNew.error, 'version', '对方较新应返回 version 错误');
  assert.ok(rNew.message.includes('更新本机'), '应提示更新本机：' + rNew.message);
  assert.strictEqual(mock.postSeen, false, '版本不兼容时不应 POST 数据');
  console.log('TEST clientBlockedNew ' + JSON.stringify({ ok: rNew.ok, error: rNew.error, posted: mock.postSeen }));

  // 6) 客户端：旧服务器（无 /version、无日记同步能力）应被拦住，避免同步丢日记
  const oldPort = 47994;
  const legacyExp = sync.exportSyncJson(makeData('2468'), 0);
  delete legacyExp.app_version; delete legacyExp.sync_version; delete legacyExp.sync_min; delete legacyExp.sync_features; delete legacyExp.sync_requires;
  legacyExp.tasks = [task('legacy-phone-task', '旧手机同步来的任务')];
  const oldSrv = http.createServer((req, res) => {
    const p = req.url.split('?')[0];
    if (p === '/version') { res.writeHead(404, { 'Content-Type': 'text/plain' }); res.end('no'); return; }
    if (p === '/sync') {
      let n = 0; req.on('data', c => n += c.length); req.on('end', () => {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify(legacyExp));
      });
      return;
    }
    res.writeHead(404); res.end('no');
  });
  await new Promise(r => oldSrv.listen(oldPort, '127.0.0.1', r));
  const rLegacy = await engine.syncWithPeer('127.0.0.1', oldPort, true);
  assert.strictEqual(rLegacy.ok, false, '旧版服务器缺少日记同步能力应被拦住：' + JSON.stringify(rLegacy));
  assert.strictEqual(rLegacy.error, 'version');
  const afterLegacy = engine.loadData();
  assert.ok(!afterLegacy.tasks.some(t => t.uuid === 'legacy-phone-task'), '旧版任务不应被合并');
  console.log('TEST clientLegacy ' + JSON.stringify({ ok: rLegacy.ok, error: rLegacy.error, merged: false }));

  // 7) 错误提示方向：recipient_message 不区分本机/对方
  const errMsg = sync.syncErrorMessageOf(sync.syncErrorJson({ message: 'server perspective', needUpdate: 'self' }));
  assert.ok(errMsg.includes('两台设备') && errMsg.includes('更新') && errMsg.includes('不能同步'), '接收方提示应中性明确');
  console.log('TEST errorMessage ' + errMsg);

  mock.close(); oldSrv.close();
  try { engine.server && engine.server.close(); } catch (_) {}
  console.log('SYNC_VERSION_TEST pass=true');
  process.exit(0);
})().catch(e => { console.error('SYNC_VERSION_TEST pass=false', e); process.exit(1); });
