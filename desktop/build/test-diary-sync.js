const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const sync = require('../sync');
const dc = require('../diary-crypto');

const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'yiri-diary-sync-'));
const mediaDir = path.join(tmp, 'diary_media');
fs.mkdirSync(mediaDir, { recursive: true });

function mkData() {
  const d = {
    nextId: 1, tasks: [], notes: [], sessions: [], records: [], appUsage: [],
    diaries: [], diaryMedia: [], diaryAuth: null, tombstones: [],
    settings: { sync: { enabled: false, pairCode: '1234', deviceName: '电脑', deviceTag: '111111', manualPeer: '' } }
  };
  sync.ensureSyncData(d);
  return d;
}

// 1) 加密格式自检 + 密码凭据
const key = dc.deriveKey('abc123');
const plain = JSON.stringify({ title: '标题', content: '正文', images: ['img-1'] });
const enc = dc.encryptString(key, plain);
assert.strictEqual(dc.decryptString(key, enc), plain);
assert.strictEqual(dc.decryptString(dc.deriveKey('wrong'), enc), null);
const auth = dc.makeCredential('abc123', 0, 1000);
assert.strictEqual(dc.verifyCredential(auth, 'abc123'), true);
assert.strictEqual(dc.verifyCredential(auth, 'bad'), false);
assert.strictEqual(dc.authHash('salt', 'pw').length, 64);

// 2) 导出字段 & 同步能力
const me = sync.localSyncMeta('电脑', '111111');
assert.deepStrictEqual(me.sync_requires, ['diary_encrypted', 'diary_password_sync', 'diary_media']);
assert(me.sync_features.includes('diary_media'));
const data = mkData();
const exported = sync.exportSyncJson(data, 0);
assert(Array.isArray(exported.diaries) && Array.isArray(exported.diary_media));
// 与手机 v3.42 互认
const mobileMeta = sync.peerMetaFromJson({ app_version: '3.42.0', sync_version: 1, sync_min: 1,
  sync_features: ['base','app_usage','note_files','tombstones','diary_encrypted','diary_password_sync','diary_media'],
  sync_requires: ['diary_encrypted','diary_password_sync','diary_media'] });
assert.strictEqual(sync.checkSyncCompat(mobileMeta).ok, true);
// 旧手机没有 diary_media 被拦住
const oldMeta = sync.peerMetaFromJson({ app_version: '3.39.0', sync_version: 1, sync_min: 1,
  sync_features: ['base','app_usage','note_files','tombstones'], sync_requires: ['diary_encrypted'] });
assert.strictEqual(sync.checkSyncCompat(oldMeta).ok, false);

// 3) 接收手机发来的日记 + 密码凭据 + 图片元信息
const imgBytes = dc.encryptBytes(key, Buffer.from([0xff, 0xd8, 0xff, 0x01, 0x02]));
const incoming = {
  app_version: '3.42.0', sync_version: 1, sync_min: 1,
  sync_features: ['base','app_usage','note_files','tombstones','diary_encrypted','diary_password_sync','diary_media','apk_update'],
  sync_requires: ['diary_encrypted','diary_password_sync','diary_media'],
  diaries: [{ uuid: 'd-1', enc, created_ms: 1000, updated_ms: 2000, rev: 1, rev_dev: 'phone' }],
  diary_auth: { salt: auth.salt, hash: auth.hash, algo: auth.algo, ver: auth.ver },
  diary_media: [{ uuid: 'img-1', size: 5, updated_ms: 2000 }],
  tombstones: [], tasks: [], notes: [], note_files: [], sessions: [], records: [], app_usage: []
};
let r = sync.mergeSyncJson(data, incoming, { mediaDir });
assert(data.directories || true);
assert.strictEqual(data.diaries.length, 1);
assert.strictEqual(data.diaries[0].enc, enc);
assert.strictEqual(data.diaryAuth.hash, auth.hash);
assert.strictEqual(data.diaryMedia.length, 1);
const out = sync.exportSyncJson(data, 0);
assert.strictEqual(out.diaries[0].enc, enc);
assert.strictEqual(out.diary_auth.salt, auth.salt);
// 缺图片文件 → 清单里出现，写入文件后消失
assert.deepStrictEqual(sync.missingDiaryMedia(data, mediaDir).map(m => m.uuid), ['img-1']);
fs.writeFileSync(sync.diaryMediaPath(mediaDir, 'img-1'), imgBytes);
assert.strictEqual(sync.missingDiaryMedia(data, mediaDir).length, 0);
assert.deepStrictEqual(dc.decryptBytes(key, fs.readFileSync(sync.diaryMediaPath(mediaDir, 'img-1'))), Buffer.from([0xff, 0xd8, 0xff, 0x01, 0x02]));

// 4) 电脑删除 → addDiffTombstones 生成 diary / diary_media 墓碑
const beforeDel = JSON.parse(JSON.stringify(data));
const afterDel = JSON.parse(JSON.stringify(data));
afterDel.diaries = []; afterDel.diaryMedia = [];
sync.addDiffTombstones(beforeDel, afterDel, 5000);
assert(afterDel.tombstones.some(t => t.uuid === 'd-1' && t.kind === 'diary'));
assert(afterDel.tombstones.some(t => t.uuid === 'img-1' && t.kind === 'diary_media'));

// 5) 对方墓碑删除 → 本机删除日记、媒体元信息与密文文件
const delInc = {
  app_version: '3.42.0', sync_version: 1, sync_min: 1,
  sync_features: incoming.sync_features, sync_requires: incoming.sync_requires,
  diaries: [], diary_media: [],
  tombstones: [
    { uuid: 'd-1', kind: 'diary', deleted_ms: 9000 },
    { uuid: 'img-1', kind: 'diary_media', deleted_ms: 9000 }
  ], tasks: [], notes: [], note_files: [], sessions: [], records: [], app_usage: []
};
r = sync.mergeSyncJson(data, delInc, { mediaDir, deleteMediaFile: (u) => { try { fs.unlinkSync(sync.diaryMediaPath(mediaDir, u)); } catch (_) {} } });
assert.strictEqual(data.diaries.length, 0);
assert.strictEqual(data.diaryMedia.length, 0);
assert.strictEqual(fs.existsSync(sync.diaryMediaPath(mediaDir, 'img-1')), false);
assert.strictEqual(r.removed, 2);

// 6) 同步新密码凭据覆盖旧凭据；旧版本号不覆盖新凭据
const auth2 = dc.makeCredential('newpw', auth.ver, 2000);
const incAuth = { app_version: '3.42.0', sync_version: 1, sync_min: 1, sync_features: incoming.sync_features, sync_requires: incoming.sync_requires,
  diary_auth: auth2, diaries: [], diary_media: [], tombstones: [], tasks: [], notes: [], note_files: [], sessions: [], records: [], app_usage: [] };
sync.mergeSyncJson(data, incAuth, { mediaDir });
assert.strictEqual(data.diaryAuth.ver, auth2.ver);
assert.strictEqual(dc.verifyCredential(data.diaryAuth, 'newpw'), true);
sync.mergeSyncJson(data, Object.assign({}, incAuth, { diary_auth: auth }), { mediaDir });
assert.strictEqual(data.diaryAuth.ver, auth2.ver);

fs.rmSync(tmp, { recursive: true, force: true });
console.log('DIARY_SYNC_OK crypto=ok compat=ok merge=ok media=ok tombstone=ok auth=ok');
