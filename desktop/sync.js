/**
 * 一日 · 电脑版 — WiFi 局域网同步（与手机版 WifiSync.kt 协议兼容）
 *
 * 协议：
 *   HTTP  TCP 47831  /ping  /sync  /file?u=<uuid>  （请求头 X-Yiri-Code / X-Yiri-Since）
 *   UDP  47832       YIRI1|httpPort|pairCode|deviceTag 广播/组播/子网广播发现 + YIRI2 单播回包
 *   数据：手机版 exportJson/syncJsonSince/mergeJson 的整库 / 增量 JSON，按 uuid + rev + rev_dev + updated_ms 合并，
 *        删除走 tombstones；笔记附件二进制单独走 /file。电脑版内部用数字 id + camelCase 字段，这里做双向适配。
 */
const fs = require('fs');
const path = require('path');
const os = require('os');
const http = require('http');
const dgram = require('dgram');
const crypto = require('crypto');
const { URL } = require('url');

const HTTP_PORT = Number(process.env.YIRI_SYNC_HTTP_PORT) || 47831;
const UDP_PORT = Number(process.env.YIRI_SYNC_UDP_PORT) || 47832;
const GROUP = '224.0.0.167';
const MAGIC = 'YIRI1';
const MAGIC2 = 'YIRI2';
const PEER_TTL = 40000;
const HEARTBEAT_GAP = 25000;
const NUDGE_DELAY = 700;
const SYNC_SLACK = 5 * 60 * 1000;
const FULL_GAP = 10 * 60 * 1000;
const MAX_FILE = 64 * 1024 * 1024;
const SCHEMA = 20;
const APP_VERSION = require('./package.json').version;
const SYNC_VERSION = 1;
const SYNC_MIN = 1;
const SYNC_FEATURES = ['base', 'app_usage', 'note_files', 'tombstones', 'diary_encrypted', 'diary_password_sync', 'diary_media'];
const SYNC_REQUIRES = ['diary_encrypted', 'diary_password_sync', 'diary_media'];

/** 本机同步版本 / 能力（与手机端 SyncCompat.kt 字段一致） */
function localSyncMeta(deviceName, deviceTag) {
  return {
    app: '一日',
    app_version: APP_VERSION,
    sync_version: SYNC_VERSION,
    sync_min: SYNC_MIN,
    sync_features: SYNC_FEATURES.slice(),
    sync_requires: SYNC_REQUIRES.slice(),
    device_name: String(deviceName || ''),
    device_tag: String(deviceTag || ''),
    schema: SCHEMA
  };
}
function _csvSet(v) {
  return new Set(String(v == null ? '' : v).split(/[\s,;]+/).map(x => x.trim()).filter(Boolean));
}
function peerMetaFromJson(root) {
  const o = root && typeof root === 'object' ? root : {};
  const hasAny = Object.prototype.hasOwnProperty.call(o, 'sync_version') || Object.prototype.hasOwnProperty.call(o, 'sync_min') ||
    Object.prototype.hasOwnProperty.call(o, 'sync_features') || Object.prototype.hasOwnProperty.call(o, 'sync_requires') ||
    Object.prototype.hasOwnProperty.call(o, 'app_version');
  return {
    appVersion: String(o.app_version || ''),
    syncVersion: Number.isFinite(Number(o.sync_version)) && o.sync_version != null ? Number(o.sync_version) : 1,
    syncMin: Number.isFinite(Number(o.sync_min)) && o.sync_min != null ? Number(o.sync_min) : 1,
    features: _csvSet(Array.isArray(o.sync_features) ? o.sync_features.join(',') : o.sync_features),
    requires: _csvSet(Array.isArray(o.sync_requires) ? o.sync_requires.join(',') : o.sync_requires),
    deviceName: String(o.device_name || ''),
    deviceTag: String(o.device_tag || ''),
    legacy: !hasAny
  };
}
function _decodeHeader(v) {
  const s = String(v || '');
  if (!s) return '';
  try { return decodeURIComponent(s); } catch (_) { return s; }
}
function peerMetaFromHeaders(headers) {
  const h = headers || {};
  const hasAny = h['x-yiri-sync-version'] !== undefined || h['x-yiri-sync-min'] !== undefined ||
    h['x-yiri-sync-features'] !== undefined || h['x-yiri-sync-requires'] !== undefined ||
    h['x-yiri-app-version'] !== undefined;
  if (!hasAny) {
    return {
      appVersion: '', syncVersion: 1, syncMin: 1, features: new Set(), requires: new Set(),
      deviceName: _decodeHeader(h['x-yiri-device-name']), deviceTag: String(h['x-yiri-device-tag'] || ''),
      legacy: true
    };
  }
  const num = (v, d) => { const n = Number(v); return Number.isFinite(n) ? n : d; };
  return {
    appVersion: String(h['x-yiri-app-version'] || ''),
    syncVersion: num(h['x-yiri-sync-version'], 1),
    syncMin: num(h['x-yiri-sync-min'], 1),
    features: _csvSet(h['x-yiri-sync-features']),
    requires: _csvSet(h['x-yiri-sync-requires']),
    deviceName: _decodeHeader(h['x-yiri-device-name']),
    deviceTag: String(h['x-yiri-device-tag'] || ''),
    legacy: false
  };
}
function checkSyncCompat(peer) {
  const p = peer || { appVersion: '', syncVersion: 1, syncMin: 1, features: new Set(), requires: new Set(), legacy: true };
  const label = p.appVersion ? 'v' + p.appVersion : '旧版本（3.29.0 之前）';
  const version = Number(p.syncVersion) || 0;
  const min = Number(p.syncMin) || 0;
  const features = p.features instanceof Set ? p.features : _csvSet(p.features);
  const requires = p.requires instanceof Set ? p.requires : _csvSet(p.requires);
  if (version < SYNC_MIN || min < SYNC_MIN) {
    return {
      ok: false, needUpdate: 'other',
      message: '版本不兼容：对方' + label + '较旧，本机 v' + APP_VERSION + ' 的新同步功能需要对方更新后才能同步。请先更新对方的一日 App，再重新同步。'
    };
  }
  if (min > SYNC_VERSION) {
    return {
      ok: false, needUpdate: 'self',
      message: '版本不兼容：对方' + label + '较新，包含本机还不支持的同步功能，不能同步以免数据混乱。请先更新本机的一日电脑版到最新版，再重新同步。'
    };
  }
  const missingByMe = [...requires].filter(x => !SYNC_FEATURES.includes(x));
  if (missingByMe.length) {
    return {
      ok: false, needUpdate: 'self',
      message: '版本不兼容：对方' + label + '使用的新同步功能（' + missingByMe.join('、') + '）本机还不支持，不能同步。请先更新本机的一日电脑版到最新版，再重新同步。'
    };
  }
  const missingByPeer = SYNC_REQUIRES.filter(x => !features.has(x));
  if (missingByPeer.length) {
    return {
      ok: false, needUpdate: 'other',
      message: '版本不兼容：本机 v' + APP_VERSION + ' 的同步功能需要对方' + label + '也支持（' + missingByPeer.join('、') + '），对方版本过旧，不能同步。请先更新对方的一日 App，再重新同步。'
    };
  }
  return { ok: true, needUpdate: '', message: '' };
}
function syncErrorJson(res) {
  return JSON.stringify({
    app: '一日',
    sync_error: 'update_required',
    message: res.message || '版本不兼容，请先更新后再同步',
    recipient_message: '版本不兼容：双方的一日 App 版本不一致，不能同步以免数据混乱。请先把两台设备都更新到最新版后再同步。',
    need_update: res.needUpdate || '',
    local_app_version: APP_VERSION,
    local_sync_version: SYNC_VERSION
  });
}
function syncErrorMessageOf(text) {
  if (!text || !String(text).trim().startsWith('{')) return null;
  let o;
  try { o = JSON.parse(text); } catch (_) { return null; }
  if (!o || !o.sync_error) return null;
  return String(o.recipient_message || o.message || '版本不兼容，请先更新后再同步');
}

function genUuid() {
  return crypto.randomUUID();
}
function dayKeyOf(ms) {
  const d = new Date(Number(ms) || Date.now());
  return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
}
function genPairCode() {
  return String(1000 + Math.floor(Math.random() * 9000));
}
function genDeviceTag() {
  return String(100000 + Math.floor(Math.random() * 900000));
}

function ensureSyncData(data) {
  let changed = false;
  if (!data || typeof data !== 'object') return false;
  if (!data.settings || typeof data.settings !== 'object') { data.settings = {}; changed = true; }
  if (!data.settings.sync || typeof data.settings.sync !== 'object') {
    data.settings.sync = { enabled: false, pairCode: genPairCode(), deviceName: '电脑', deviceTag: genDeviceTag(), manualPeer: '' };
    changed = true;
  }
  const sc = data.settings.sync;
  if (typeof sc.enabled !== 'boolean') { sc.enabled = !!sc.enabled; changed = true; }
  if (!/^\d{4}$/.test(String(sc.pairCode || ''))) { sc.pairCode = genPairCode(); changed = true; }
  else sc.pairCode = String(sc.pairCode);
  if (!sc.deviceName || typeof sc.deviceName !== 'string') { sc.deviceName = '电脑'; changed = true; }
  sc.deviceName = String(sc.deviceName).trim().slice(0, 20) || '电脑';
  if (!/^\d{6}$/.test(String(sc.deviceTag || ''))) { sc.deviceTag = genDeviceTag(); changed = true; }
  else sc.deviceTag = String(sc.deviceTag);
  if (typeof sc.manualPeer !== 'string') { sc.manualPeer = ''; changed = true; }
  if (!Array.isArray(data.tombstones)) { data.tombstones = []; changed = true; }
  if (!Array.isArray(data.tasks)) data.tasks = [];
  if (!Array.isArray(data.notes)) data.notes = [];
  if (!Array.isArray(data.sessions)) data.sessions = [];
  if (!Array.isArray(data.records)) data.records = [];
  if (!Array.isArray(data.appUsage)) { data.appUsage = []; changed = true; }
  if (!Array.isArray(data.diaries)) { data.diaries = []; changed = true; }
  if (!Array.isArray(data.diaryMedia)) { data.diaryMedia = []; changed = true; }
  if (data.diaryAuth !== undefined && (data.diaryAuth === null || typeof data.diaryAuth !== 'object')) { data.diaryAuth = null; changed = true; }

  const tag = sc.deviceTag;
  const now = Date.now();
  const stamp = (obj, fallback) => {
    if (!obj.uuid) { obj.uuid = genUuid(); changed = true; }
    if (!obj.rev) { obj.rev = 1; changed = true; }
    if (!obj.revDev) { obj.revDev = tag; changed = true; }
    if (!obj.updatedMs) { obj.updatedMs = fallback || now; changed = true; }
    if (!obj.createdMs) { obj.createdMs = obj.updatedMs || fallback || now; changed = true; }
  };
  for (const t of data.tasks) stamp(t, t.createdMs || t.doneAt || now);
  for (const n of data.notes) {
    stamp(n, n.updatedMs || n.createdMs || now);
    if (!Array.isArray(n.attachments)) { n.attachments = []; changed = true; }
    for (const a of n.attachments) {
      if (!a.id) { a.id = 'a' + (a.uuid || genUuid()).slice(0, 8); changed = true; }
      stamp(a, a.createdMs || now);
      if (!a.kind) { a.kind = kindFromMime(a.mime || '', a.name || ''); changed = true; }
    }
  }
  for (const s of data.sessions) stamp(s, s.startMs || s.endMs || now);
  for (const r of data.records) stamp(r, r.ts || now);
  for (const u of data.appUsage) {
    stamp(u, u.startMs || u.updatedMs || now);
    if (!u.device) { u.device = 'unknown'; changed = true; }
    if (!u.deviceName) { u.deviceName = '未知设备'; changed = true; }
    if (!u.day) { u.day = dayKeyOf(u.startMs); changed = true; }
  }
  // 日记只存密文；媒体只存元信息，密文文件单独放在 diary_media/<uuid>.bin
  for (const d of data.diaries) {
    if (!d.uuid) { d.uuid = genUuid(); changed = true; }
    if (typeof d.enc !== 'string') { d.enc = ''; changed = true; }
    if (!d.createdMs) { d.createdMs = d.updatedMs || now; changed = true; }
    if (!d.updatedMs) { d.updatedMs = d.createdMs; changed = true; }
    const tag = sc.deviceTag;
    if (!d.rev) { d.rev = 1; changed = true; }
    if (!d.revDev) { d.revDev = tag; changed = true; }
  }
  for (const m of data.diaryMedia) {
    if (!m.uuid) { m.uuid = genUuid(); changed = true; }
    if (!m.updatedMs) { m.updatedMs = now; changed = true; }
    if (typeof m.size !== 'number') { m.size = Number(m.size) || 0; changed = true; }
  }
  // 规范化墓碑
  const cleanTombs = [];
  const seen = new Set();
  for (const t of data.tombstones) {
    if (!t || !t.uuid) continue;
    const it = { uuid: String(t.uuid), kind: String(t.kind || 'task'), deletedMs: Number(t.deletedMs ?? t.deleted_ms ?? 0) };
    if (!it.deletedMs) continue;
    if (seen.has(it.uuid)) continue;
    seen.add(it.uuid);
    cleanTombs.push(it);
  }
  if (cleanTombs.length !== data.tombstones.length) { data.tombstones = cleanTombs; changed = true; }
  return changed;
}

function mimeFromAttachment(att) {
  if (att && att.mime) return att.mime;
  const name = String((att && att.name) || '').toLowerCase();
  const ext = name.includes('.') ? name.slice(name.lastIndexOf('.')) : '';
  const map = {
    '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.gif': 'image/gif',
    '.webp': 'image/webp', '.bmp': 'image/bmp', '.svg': 'image/svg+xml',
    '.pdf': 'application/pdf', '.txt': 'text/plain', '.md': 'text/markdown',
    '.doc': 'application/msword', '.docx': 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
    '.xls': 'application/vnd.ms-excel', '.xlsx': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    '.ppt': 'application/vnd.ms-powerpoint', '.pptx': 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
    '.zip': 'application/zip', '.mp3': 'audio/mpeg', '.m4a': 'audio/mp4', '.wav': 'audio/wav', '.mp4': 'video/mp4'
  };
  return map[ext] || 'application/octet-stream';
}
function kindFromMime(mime, name) {
  const m = String(mime || '').toLowerCase();
  const n = String(name || '').toLowerCase();
  if (m.startsWith('image/') || /\.(png|jpe?g|gif|webp|bmp|svg)$/.test(n)) return 'image';
  if (m === 'application/pdf' || n.endsWith('.pdf')) return 'pdf';
  return 'file';
}
function safeExt(name) {
  const n = String(name || '');
  const i = n.lastIndexOf('.');
  if (i <= 0) return '';
  const ext = n.slice(i).toLowerCase();
  return /^[.][a-z0-9]{1,8}$/.test(ext) ? ext : '';
}
function attachmentPathForIncoming(attachDir, uuid, name, mime) {
  let ext = safeExt(name);
  if (!ext) {
    const map = {
      'image/png': '.png', 'image/jpeg': '.jpg', 'image/gif': '.gif', 'image/webp': '.webp', 'image/bmp': '.bmp',
      'image/svg+xml': '.svg', 'application/pdf': '.pdf', 'text/plain': '.txt', 'application/zip': '.zip'
    };
    ext = map[String(mime || '').toLowerCase()] || '';
  }
  const safe = String(uuid || genUuid()).replace(/[^a-zA-Z0-9_-]/g, '_');
  return path.join(attachDir, safe + ext);
}

function isNewer(inRev, inDev, lRev, lDev, inUpd, lUpd) {
  if (inUpd !== lUpd && Math.abs(inUpd - lUpd) > 1500) return inUpd > lUpd;
  if (inRev !== lRev) return inRev > lRev;
  if (inRev > 0) return String(inDev) > String(lDev);
  return inUpd > lUpd;
}
function jbool(o, key) {
  const v = o[key];
  if (typeof v === 'boolean') return v;
  if (typeof v === 'number') return v !== 0;
  if (typeof v === 'string') return v === '1' || v.toLowerCase() === 'true';
  return false;
}
function jnum(v, def = 0) {
  const n = Number(v);
  return Number.isFinite(n) ? n : def;
}
function jnullnum(v) {
  if (v === null || v === undefined || v === '') return null;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}

function maxUpdatedMs(data) {
  let m = 0;
  for (const t of data.tasks || []) if ((t.updatedMs || 0) > m) m = t.updatedMs || 0;
  for (const n of data.notes || []) {
    if ((n.updatedMs || 0) > m) m = n.updatedMs || 0;
    for (const a of n.attachments || []) if ((a.updatedMs || 0) > m) m = a.updatedMs || 0;
  }
  for (const s of data.sessions || []) if ((s.updatedMs || 0) > m) m = s.updatedMs || 0;
  for (const r of data.records || []) if ((r.updatedMs || 0) > m) m = r.updatedMs || 0;
  for (const u of data.appUsage || []) if ((u.updatedMs || 0) > m) m = u.updatedMs || 0;
  for (const d of data.diaries || []) if ((d.updatedMs || 0) > m) m = d.updatedMs || 0;
  for (const x of data.diaryMedia || []) if ((x.updatedMs || 0) > m) m = x.updatedMs || 0;
  return m;
}

function findAttachment(data, uuid) {
  for (const n of data.notes || []) {
    for (const a of n.attachments || []) {
      if (a.uuid === uuid) return { note: n, att: a };
    }
  }
  return null;
}

/** 转成手机版 exportJson 的 JSON 结构（只带 since 之后改过的行；since<=0 为整库） */
function exportSyncJson(data, since = 0) {
  const s = Number(since) || 0;
  const now = Date.now();
  const uuidMap = new Map();
  for (const t of data.tasks || []) uuidMap.set(t.id, t.uuid || '');
  const after = (obj) => s <= 0 || (obj.updatedMs || 0) > s;

  const tasks = [];
  for (const t of data.tasks || []) {
    if (!after(t)) continue;
    tasks.push({
      uuid: t.uuid,
      title: t.title || '',
      note: t.note == null ? null : String(t.note),
      tag: t.tag == null || String(t.tag).trim() === '' ? null : String(t.tag),
      memo_id: jnum(t.memoId, 0),
      prio: jnum(t.prio, 1),
      start_ms: t.startMs == null ? null : jnum(t.startMs, 0),
      dur_min: jnum(t.durMin, 0),
      done: !!t.done,
      done_at: t.doneAt == null ? null : jnum(t.doneAt, 0),
      marked: !!t.marked,
      rev: jnum(t.rev, 1),
      rev_dev: t.revDev || '',
      flag: jnum(t.flag, 0),
      src_id: 0,
      // 扩展字段：安卓忽略，电脑↔电脑同步时用来恢复「逾期派生待办 → 原任务」的关系
      src_uuid: t.srcId ? (uuidMap.get(t.srcId) || '') : '',
      resched: jnum(t.resched, 0),
      backdated: jnum(t.backdated, 0),
      parent_uuid: uuidMap.get(t.parentId) || '',
      origin_uuid: uuidMap.get(t.originId) || '',
      in_todo: t.inTodo ? 1 : 0,
      tree_root: jnum(t.treeRoot, 0),
      is_body: jnum(t.isBody, 0),
      quad: jnum(t.quad, 3),
      cycle: jnum(t.cycle, 0),
      cycle_days: t.cycleDays == null ? null : String(t.cycleDays),
      cycle_n: jnum(t.cycleN, 1),
      body_time: jnum(t.bodyTime, -1),
      for_day: jnum(t.forDay, 0),
      last_done_ms: jnum(t.lastDoneMs, 0),
      created_ms: jnum(t.createdMs, now),
      updated_ms: jnum(t.updatedMs, now),
      // 电脑版额外带上（安卓会忽略，电脑↔电脑同步保留顺序）
      ord: jnum(t.ord, 0),
      cyc_into: jnum(t.cycInto, 0)
    });
  }

  const notes = [];
  const noteFiles = [];
  for (const n of data.notes || []) {
    if (after(n)) {
      notes.push({
        uuid: n.uuid,
        title: n.title || '',
        body: n.body || '',
        created_ms: jnum(n.createdMs, now),
        updated_ms: jnum(n.updatedMs, now),
        rev: jnum(n.rev, 1),
        rev_dev: n.revDev || ''
      });
    }
    for (const a of n.attachments || []) {
      if (!after(a)) continue;
      noteFiles.push({
        uuid: a.uuid,
        note_uuid: n.uuid,
        name: a.name || '附件',
        mime: mimeFromAttachment(a),
        size: jnum(a.size, 0),
        created_ms: jnum(a.createdMs, now),
        updated_ms: jnum(a.updatedMs, now),
        rev: jnum(a.rev, 1),
        rev_dev: a.revDev || ''
      });
    }
  }

  const sessions = [];
  for (const x of data.sessions || []) {
    if (!after(x)) continue;
    const start = jnum(x.startMs, 0);
    const end = x.endMs != null ? jnum(x.endMs, start + jnum(x.durMs, 0)) : (x.durMs ? start + jnum(x.durMs, 0) : null);
    sessions.push({
      id: jnum(x.id, 0),
      task_id: 0,
      title: x.title || '',
      start_ms: start,
      end_ms: end,
      paused_ms: 0,
      paused_at: 0,
      uuid: x.uuid,
      task_uuid: uuidMap.get(x.taskId) || '',
      rev: jnum(x.rev, 1),
      rev_dev: x.revDev || '',
      updated_ms: jnum(x.updatedMs, end || start || now)
    });
  }

  const records = [];
  for (const r of data.records || []) {
    if (!after(r)) continue;
    records.push({
      id: jnum(r.id, 0),
      kind: r.kind || '',
      task_id: 0,
      title: r.title || '',
      ts_ms: jnum(r.ts, now),
      detail: r.detail == null ? null : String(r.detail),
      uuid: r.uuid,
      task_uuid: uuidMap.get(r.taskId) || '',
      rev: jnum(r.rev, 1),
      rev_dev: r.revDev || '',
      updated_ms: jnum(r.updatedMs, r.ts || now)
    });
  }

  const app_usage = [];
  for (const u of data.appUsage || []) {
    if (!after(u)) continue;
    app_usage.push({
      uuid: u.uuid,
      device: u.device || '',
      device_name: u.deviceName || '',
      day: u.day || dayKeyOf(u.startMs),
      pkg: u.pkg || '',
      label: u.label || u.pkg || '',
      start_ms: jnum(u.startMs, 0),
      end_ms: jnum(u.endMs, 0),
      updated_ms: jnum(u.updatedMs, u.startMs || now),
      rev: jnum(u.rev, 1),
      rev_dev: u.revDev || ''
    });
  }

  const diaries = [];
  for (const d of data.diaries || []) {
    if (!after(d)) continue;
    diaries.push({
      uuid: d.uuid,
      enc: d.enc || '',
      created_ms: jnum(d.createdMs, now),
      updated_ms: jnum(d.updatedMs, now),
      rev: jnum(d.rev, 1),
      rev_dev: d.revDev || ''
    });
  }

  const diaryMedia = [];
  for (const m of data.diaryMedia || []) {
    if (!after(m)) continue;
    diaryMedia.push({ uuid: m.uuid, size: jnum(m.size, 0), updated_ms: jnum(m.updatedMs, now) });
  }

  const tombstones = [];
  for (const t of data.tombstones || []) {
    if (s > 0 && (t.deletedMs || 0) <= s) continue;
    tombstones.push({ uuid: t.uuid, kind: t.kind || 'task', deleted_ms: jnum(t.deletedMs, 0) });
  }

  return {
    app: '一日',
    schema: SCHEMA,
    app_version: APP_VERSION,
    sync_version: SYNC_VERSION,
    sync_min: SYNC_MIN,
    sync_features: SYNC_FEATURES.slice(),
    sync_requires: SYNC_REQUIRES.slice(),
    exported_at: now,
    since: s,
    tasks,
    sessions,
    records,
    memos: [],
    notes,
    note_files: noteFiles,
    app_usage,
    diaries,
    diary_auth: data.diaryAuth && data.diaryAuth.hash && data.diaryAuth.salt ? {
      salt: String(data.diaryAuth.salt), hash: String(data.diaryAuth.hash),
      algo: String(data.diaryAuth.algo || 'pbkdf2'), ver: jnum(data.diaryAuth.ver, 0)
    } : null,
    diary_media: diaryMedia,
    tombstones
  };
}

/** 合并手机版（或另一台电脑版）发来的同步 JSON 到电脑版数据；返回 {added, updated, removed, message} */
function mergeSyncJson(data, inc, opts = {}) {
  const compat = checkSyncCompat(peerMetaFromJson(inc));
  if (!compat.ok) {
    const e = new Error(compat.message);
    e.code = 'SYNC_UPDATE_REQUIRED';
    e.compat = compat;
    throw e;
  }
  const now = opts.now || Date.now();
  const attachDir = opts.attachDir || '';
  const mediaDir = opts.mediaDir || '';
  const pathFor = opts.pathForAttachment || ((uuid, name, mime) => path.join(attachDir || '.', String(uuid) + safeExt(name)));
  let nextId = jnum(data.nextId, 1);
  const maxOf = (arr) => arr.reduce((m, x) => Math.max(m, jnum(x.id, 0)), 0);
  nextId = Math.max(nextId, maxOf(data.tasks || []) + 1, maxOf(data.notes || []) + 1, maxOf(data.sessions || []) + 1, maxOf(data.records || []) + 1, 1);
  const allocId = () => nextId++;

  data.tombstones = Array.isArray(data.tombstones) ? data.tombstones : [];
  const tombstones = data.tombstones;
  const tombMap = new Map(tombstones.map(t => [t.uuid, t]));

  function addTomb(uuid, kind, ms) {
    if (!uuid || !ms) return;
    const cur = tombMap.get(uuid);
    if (cur) {
      if (ms > (cur.deletedMs || 0)) { cur.deletedMs = ms; if (kind) cur.kind = kind; }
      return;
    }
    const t = { uuid, kind: kind || 'task', deletedMs: ms };
    tombstones.push(t);
    tombMap.set(uuid, t);
  }
  function removeTomb(uuid) {
    if (!tombMap.has(uuid)) return;
    const i = tombstones.findIndex(t => t.uuid === uuid);
    if (i >= 0) tombstones.splice(i, 1);
    tombMap.delete(uuid);
  }
  function tombOf(uuid) { return tombMap.get(uuid)?.deletedMs || 0; }

  let added = 0, updated = 0, removed = 0;

  // 日记密码凭据：比本机新就接管（新设备不用再单独设密码；改密码后随同步生效）
  const authIn = inc.diary_auth && typeof inc.diary_auth === 'object' ? inc.diary_auth : null;
  if (authIn && authIn.hash && authIn.salt) {
    const inVer = jnum(authIn.ver, 0);
    const curVer = jnum(data.diaryAuth && data.diaryAuth.ver, -1);
    if (!data.diaryAuth || inVer > curVer) {
      data.diaryAuth = { salt: String(authIn.salt), hash: String(authIn.hash), algo: String(authIn.algo || 'pbkdf2'), ver: inVer };
      updated++;
    }
  }

  // ---------- 1) 墓碑 ----------
  for (const o of Array.isArray(inc.tombstones) ? inc.tombstones : []) {
    const uuid = String(o.uuid || '');
    const del = jnum(o.deleted_ms ?? o.deletedMs, 0);
    if (!uuid || del <= 0) continue;

    // 任务
    const ti = (data.tasks || []).findIndex(t => t.uuid === uuid);
    if (ti >= 0) {
      const local = data.tasks[ti];
      if (del >= jnum(local.updatedMs, 0)) {
        data.tasks.splice(ti, 1);
        removed++;
        addTomb(uuid, o.kind || 'task', del);
      } else {
        removeTomb(uuid);
      }
    }
    // 会话
    const si = (data.sessions || []).findIndex(s => s.uuid === uuid);
    if (si >= 0) {
      const local = data.sessions[si];
      if (del >= jnum(local.updatedMs, 0)) {
        data.sessions.splice(si, 1);
        removed++;
        addTomb(uuid, o.kind || 'session', del);
      } else removeTomb(uuid);
    }
    // 记录
    const ri = (data.records || []).findIndex(r => r.uuid === uuid);
    if (ri >= 0) {
      const local = data.records[ri];
      if (del >= jnum(local.updatedMs, 0)) {
        data.records.splice(ri, 1);
        removed++;
        addTomb(uuid, o.kind || 'record', del);
      } else removeTomb(uuid);
    }
    // 笔记
    const ni = (data.notes || []).findIndex(n => n.uuid === uuid);
    if (ni >= 0) {
      const local = data.notes[ni];
      if (del >= jnum(local.updatedMs, 0)) {
        for (const a of local.attachments || []) {
          addTomb(a.uuid, 'note_file', del);
          if (opts.deleteFile) { try { opts.deleteFile(a.path); } catch (_) {} }
        }
        data.notes.splice(ni, 1);
        removed++;
        addTomb(uuid, o.kind || 'note', del);
      } else removeTomb(uuid);
    }
    // 附件
    const found = findAttachment(data, uuid);
    if (found) {
      if (del >= jnum(found.att.updatedMs, 0)) {
        found.note.attachments = (found.note.attachments || []).filter(a => a.uuid !== uuid);
        removed++;
        addTomb(uuid, o.kind || 'note_file', del);
        if (opts.deleteFile) { try { opts.deleteFile(found.att.path); } catch (_) {} }
      } else removeTomb(uuid);
    }
    // 日记
    const di = (data.diaries || []).findIndex(d => d.uuid === uuid);
    if (di >= 0) {
      const local = data.diaries[di];
      if (del >= jnum(local.updatedMs, 0)) {
        data.diaries.splice(di, 1);
        removed++;
        addTomb(uuid, o.kind || 'diary', del);
      } else removeTomb(uuid);
    }
    // 日记图片（只存元信息，密文文件在 diary_media 目录）
    const mi = (data.diaryMedia || []).findIndex(m => m.uuid === uuid);
    if (mi >= 0) {
      const local = data.diaryMedia[mi];
      if (del >= jnum(local.updatedMs, 0)) {
        data.diaryMedia.splice(mi, 1);
        removed++;
        addTomb(uuid, o.kind || 'diary_media', del);
        if (opts.deleteMediaFile) { try { opts.deleteMediaFile(uuid); } catch (_) {} }
      } else removeTomb(uuid);
    }
  }

  // ---------- 2) 任务 ----------
  data.tasks = Array.isArray(data.tasks) ? data.tasks : [];
  const tasksByUuid = new Map();
  const taskIds = new Set();
  for (const t of data.tasks) {
    if (t.uuid) tasksByUuid.set(t.uuid, t);
    if (typeof t.id === 'number') taskIds.add(t.id);
  }
  const taskIn = Array.isArray(inc.tasks) ? inc.tasks : [];
  for (const o of taskIn) {
    const uuid = String(o.uuid || '');
    if (!uuid) continue;
    const incUpd = jnum(o.updated_ms ?? o.created_ms, 0);
    const tomb = tombOf(uuid);
    if (tomb > 0 && incUpd <= tomb) continue;
    if (tomb > 0) removeTomb(uuid);
    const inRev = jnum(o.rev, 0), inDev = String(o.rev_dev || '');
    let local = tasksByUuid.get(uuid);
    if (!local) {
      local = {
        id: allocId(), uuid, title: '', note: null, prio: 1, startMs: null, durMin: 0,
        done: false, doneAt: null, marked: false, createdMs: now, flag: 0, srcId: 0,
        resched: 0, backdated: 0, parentId: 0, inTodo: 1, treeRoot: 0, isBody: 0,
        originId: 0, quad: 3, cycle: 0, cycleDays: null, cycleN: 1, bodyTime: -1,
        forDay: 0, lastDoneMs: 0, tag: null, memoId: 0, ord: 0, cycInto: 0
      };
      applyTask(local, o, true);
      data.tasks.push(local);
      taskIds.add(local.id);
      tasksByUuid.set(uuid, local);
      added++;
    } else if (isNewer(inRev, inDev, jnum(local.rev, 0), String(local.revDev || ''), incUpd, jnum(local.updatedMs, 0))) {
      applyTask(local, o, false);
      updated++;
    } else {
      // 完成状态兜底（时钟差几秒时按完成时刻）
      const inDone = jbool(o, 'done');
      const inDoneAt = jnum(o.done_at, 0);
      const inLast = jnum(o.last_done_ms, 0);
      let touched = false;
      if (inDone && inDoneAt > jnum(local.doneAt, 0)) {
        local.done = true; local.doneAt = inDoneAt; touched = true;
      }
      if (inLast > jnum(local.lastDoneMs, 0)) {
        local.lastDoneMs = inLast; touched = true;
      }
      if (touched) {
        local.updatedMs = Math.max(jnum(local.updatedMs, 0), incUpd);
        updated++;
      }
    }
  }
  function applyTask(t, o, isNew) {
    t.title = String(o.title || '');
    t.note = o.note == null ? null : String(o.note);
    t.tag = o.tag == null || String(o.tag).trim() === '' ? null : String(o.tag);
    t.memoId = jnum(o.memo_id, 0);
    t.prio = jnum(o.prio, 1);
    t.startMs = jnullnum(o.start_ms);
    t.durMin = jnum(o.dur_min, 0);
    t.done = jbool(o, 'done');
    t.doneAt = jnullnum(o.done_at);
    t.marked = jbool(o, 'marked');
    t.flag = jnum(o.flag, 0);
    t.resched = jnum(o.resched, 0);
    t.backdated = jnum(o.backdated, 0);
    t.inTodo = jnum(o.in_todo, 1) ? 1 : 0;
    t.treeRoot = jnum(o.tree_root, 0);
    t.isBody = jnum(o.is_body, 0);
    t.quad = jnum(o.quad, 3);
    t.cycle = jnum(o.cycle, 0);
    t.cycleDays = o.cycle_days == null ? null : String(o.cycle_days);
    t.cycleN = jnum(o.cycle_n, 1);
    t.bodyTime = jnum(o.body_time, -1);
    t.forDay = jnum(o.for_day, 0);
    t.lastDoneMs = jnum(o.last_done_ms, 0);
    t.createdMs = jnum(o.created_ms, now);
    t.updatedMs = jnum(o.updated_ms ?? o.created_ms, now);
    t.rev = jnum(o.rev, 1);
    t.revDev = String(o.rev_dev || '');
    if (isNew || o.ord !== undefined) t.ord = jnum(o.ord, 0);
    if (isNew || o.cyc_into !== undefined) t.cycInto = jnum(o.cyc_into, 0);
    // 与手机端口径统一：待办一律 in_todo=1，自由区由 for_day=0 区分（兼容旧版电脑端同步过来的 in_todo=0 自由待办）
    if (t.isBody !== 1 && t.startMs == null) t.inTodo = 1;
  }

  // 父子 / 本体关系按 uuid 重新指
  const uuidToTaskId = new Map();
  for (const t of data.tasks) uuidToTaskId.set(t.uuid, t.id);
  for (const o of taskIn) {
    const local = tasksByUuid.get(String(o.uuid || ''));
    if (!local) continue;
    const uuid = String(o.uuid || '');
    const pu = String(o.parent_uuid || '');
    const ou = String(o.origin_uuid || '');
    // 逾期派生项：电脑端带 src_uuid；安卓端按「源任务 uuid@od」生成 uuid，也能还原出来源
    const su = String(o.src_uuid || '') || (uuid.endsWith('@od') ? uuid.slice(0, -3) : '');
    local.parentId = pu ? (uuidToTaskId.get(pu) || 0) : 0;
    local.originId = ou ? (uuidToTaskId.get(ou) || 0) : 0;
    local.srcId = su ? (uuidToTaskId.get(su) || 0) : 0;
  }
  // 清理指向不存在任务的本地引用
  for (const t of data.tasks) {
    if (t.parentId && !taskIds.has(t.parentId)) t.parentId = 0;
    if (t.originId && !taskIds.has(t.originId)) t.originId = 0;
    if (t.srcId && !taskIds.has(t.srcId)) t.srcId = 0;
  }

  // ---------- 3) 笔记 ----------
  data.notes = Array.isArray(data.notes) ? data.notes : [];
  const notesByUuid = new Map();
  for (const n of data.notes) if (n.uuid) notesByUuid.set(n.uuid, n);
  for (const o of Array.isArray(inc.notes) ? inc.notes : []) {
    const uuid = String(o.uuid || '');
    if (!uuid) continue;
    const incUpd = jnum(o.updated_ms ?? o.created_ms, 0);
    const tomb = tombOf(uuid);
    if (tomb > 0 && incUpd <= tomb) continue;
    if (tomb > 0) removeTomb(uuid);
    const inRev = jnum(o.rev, 0), inDev = String(o.rev_dev || '');
    let local = notesByUuid.get(uuid);
    if (!local) {
      local = {
        id: allocId(), uuid, title: String(o.title || ''), body: String(o.body || ''),
        attachments: [], createdMs: jnum(o.created_ms, now), updatedMs: incUpd,
        rev: jnum(o.rev, 1), revDev: String(o.rev_dev || '')
      };
      data.notes.push(local);
      notesByUuid.set(uuid, local);
      added++;
    } else if (isNewer(inRev, inDev, jnum(local.rev, 0), String(local.revDev || ''), incUpd, jnum(local.updatedMs, 0))) {
      local.title = String(o.title || '');
      local.body = String(o.body || '');
      local.createdMs = jnum(o.created_ms, local.createdMs || now);
      local.updatedMs = incUpd;
      local.rev = jnum(o.rev, 1);
      local.revDev = String(o.rev_dev || '');
      updated++;
    }
  }

  // ---------- 3b) 日记：只按密文合并，冲突规则同笔记 ----------
  data.diaries = Array.isArray(data.diaries) ? data.diaries : [];
  const diaryByUuid = new Map();
  for (const d of data.diaries) if (d.uuid) diaryByUuid.set(d.uuid, d);
  for (const o of Array.isArray(inc.diaries) ? inc.diaries : []) {
    const uuid = String(o.uuid || '');
    const enc = String(o.enc || '');
    if (!uuid || !enc) continue;
    const incUpd = jnum(o.updated_ms ?? o.created_ms, 0);
    const tomb = tombOf(uuid);
    if (tomb > 0 && incUpd <= tomb) continue;
    if (tomb > 0) removeTomb(uuid);
    const inRev = jnum(o.rev, 0), inDev = String(o.rev_dev || '');
    let local = diaryByUuid.get(uuid);
    if (!local) {
      local = {
        uuid, enc, createdMs: jnum(o.created_ms, now), updatedMs: incUpd,
        rev: jnum(o.rev, 1), revDev: String(o.rev_dev || '')
      };
      data.diaries.push(local);
      diaryByUuid.set(uuid, local);
      added++;
    } else if (isNewer(inRev, inDev, jnum(local.rev, 0), String(local.revDev || ''), incUpd, jnum(local.updatedMs, 0))) {
      local.enc = enc;
      local.createdMs = jnum(o.created_ms, local.createdMs || now);
      local.updatedMs = incUpd;
      local.rev = jnum(o.rev, 1);
      local.revDev = String(o.rev_dev || '');
      updated++;
    }
  }

  // ---------- 3c) 日记图片元信息（密文文件随后 /file 拉取） ----------
  data.diaryMedia = Array.isArray(data.diaryMedia) ? data.diaryMedia : [];
  const mediaByUuid = new Map();
  for (const m of data.diaryMedia) if (m.uuid) mediaByUuid.set(m.uuid, m);
  for (const o of Array.isArray(inc.diary_media) ? inc.diary_media : []) {
    const uuid = String(o.uuid || '');
    if (!uuid) continue;
    const incUpd = jnum(o.updated_ms, 0);
    const tomb = tombOf(uuid);
    if (tomb > 0 && incUpd <= tomb) continue;
    if (tomb > 0) removeTomb(uuid);
    const local = mediaByUuid.get(uuid);
    if (!local) {
      const m = { uuid, size: jnum(o.size, 0), updatedMs: incUpd };
      data.diaryMedia.push(m);
      mediaByUuid.set(uuid, m);
      added++;
    } else if (incUpd > jnum(local.updatedMs, 0)) {
      local.size = jnum(o.size, local.size || 0);
      local.updatedMs = incUpd;
      updated++;
    }
  }

  // ---------- 4) 笔记附件（元信息，二进制随后 /file 拉取） ----------
  const attByUuid = new Map();
  for (const n of data.notes) for (const a of n.attachments || []) if (a.uuid) attByUuid.set(a.uuid, { note: n, att: a });
  for (const o of Array.isArray(inc.note_files) ? inc.note_files : []) {
    const uuid = String(o.uuid || '');
    const noteUuid = String(o.note_uuid || '');
    if (!uuid) continue;
    const note = notesByUuid.get(noteUuid);
    if (!note) continue;
    const incUpd = jnum(o.updated_ms ?? o.created_ms, 0);
    const tomb = tombOf(uuid);
    if (tomb > 0 && incUpd <= tomb) continue;
    if (tomb > 0) removeTomb(uuid);
    const name = String(o.name || '附件');
    const mime = String(o.mime || 'application/octet-stream');
    const inRev = jnum(o.rev, 0), inDev = String(o.rev_dev || '');
    const cur = attByUuid.get(uuid);
    if (!cur) {
      let p = pathFor(uuid, name, mime);
      // 若本机已有同 uuid 文件（重复收到元信息），直接复用
      const att = {
        id: 'a' + uuid.slice(0, 8), uuid, name, mime,
        size: jnum(o.size, 0), kind: kindFromMime(mime, name),
        path: p, pending: !(p && fs.existsSync(p)),
        createdMs: jnum(o.created_ms, now), updatedMs: incUpd,
        rev: jnum(o.rev, 1), revDev: String(o.rev_dev || '')
      };
      if (!Array.isArray(note.attachments)) note.attachments = [];
      note.attachments.push(att);
      attByUuid.set(uuid, { note, att });
      added++;
    } else if (isNewer(inRev, inDev, jnum(cur.att.rev, 0), String(cur.att.revDev || ''), incUpd, jnum(cur.att.updatedMs, 0))) {
      const p = cur.att.path || pathFor(uuid, name, mime);
      cur.att.name = name;
      cur.att.mime = mime;
      cur.att.size = jnum(o.size, cur.att.size || 0);
      cur.att.kind = kindFromMime(mime, name);
      cur.att.path = p;
      cur.att.pending = !(p && fs.existsSync(p));
      cur.att.createdMs = jnum(o.created_ms, cur.att.createdMs || now);
      cur.att.updatedMs = incUpd;
      cur.att.rev = jnum(o.rev, 1);
      cur.att.revDev = String(o.rev_dev || '');
      updated++;
    }
  }

  // ---------- 5) 计时记录 ----------
  data.sessions = Array.isArray(data.sessions) ? data.sessions : [];
  const sessByUuid = new Map();
  for (const x of data.sessions) if (x.uuid) sessByUuid.set(x.uuid, x);
  for (const o of Array.isArray(inc.sessions) ? inc.sessions : []) {
    const uuid = String(o.uuid || '');
    if (!uuid) continue;
    if (tombOf(uuid) > 0) continue;
    const end = jnullnum(o.end_ms);
    const start = jnum(o.start_ms, 0);
    if (end == null || end <= 0) continue; // 电脑版只存已完成计时段
    const paused = jnum(o.paused_ms, 0);
    const incUpd = jnum(o.updated_ms, end || now);
    const taskId = uuidToTaskId.get(String(o.task_uuid || '')) || 0;
    const inRev = jnum(o.rev, 0), inDev = String(o.rev_dev || '');
    const local = sessByUuid.get(uuid);
    if (!local) {
      const s = {
        id: allocId(), uuid, taskId, title: String(o.title || ''),
        startMs: start, endMs: end, durMs: Math.max(0, end - start - paused),
        createdMs: start || incUpd, updatedMs: incUpd,
        rev: jnum(o.rev, 1), revDev: String(o.rev_dev || '')
      };
      data.sessions.push(s);
      sessByUuid.set(uuid, s);
      added++;
    } else if (isNewer(inRev, inDev, jnum(local.rev, 0), String(local.revDev || ''), incUpd, jnum(local.updatedMs, 0))) {
      local.taskId = taskId;
      local.title = String(o.title || '');
      local.startMs = start;
      local.endMs = end;
      local.durMs = Math.max(0, end - start - paused);
      local.updatedMs = incUpd;
      local.rev = jnum(o.rev, 1);
      local.revDev = String(o.rev_dev || '');
      updated++;
    }
  }

  // ---------- 6) 完成 / 取消记录（只增不改） ----------
  data.records = Array.isArray(data.records) ? data.records : [];
  const recByUuid = new Map();
  for (const r of data.records) if (r.uuid) recByUuid.set(r.uuid, r);
  for (const o of Array.isArray(inc.records) ? inc.records : []) {
    const uuid = String(o.uuid || '');
    if (!uuid) continue;
    if (tombOf(uuid) > 0 || recByUuid.has(uuid)) continue;
    const r = {
      id: allocId(), uuid,
      kind: String(o.kind || ''),
      taskId: uuidToTaskId.get(String(o.task_uuid || '')) || 0,
      title: String(o.title || ''),
      ts: jnum(o.ts_ms, now),
      detail: o.detail == null ? '' : String(o.detail),
      createdMs: jnum(o.ts_ms, now),
      updatedMs: jnum(o.updated_ms, jnum(o.ts_ms, now)),
      rev: jnum(o.rev, 1),
      revDev: String(o.rev_dev || '')
    };
    data.records.push(r);
    recByUuid.set(uuid, r);
    added++;
  }

  // ---------- 7) 应用使用记录（app_usage，只增不删，同 uuid 取更长结束时间） ----------
  data.appUsage = Array.isArray(data.appUsage) ? data.appUsage : [];
  const usageByUuid = new Map();
  for (const u of data.appUsage) if (u.uuid) usageByUuid.set(u.uuid, u);
  for (const o of Array.isArray(inc.app_usage) ? inc.app_usage : []) {
    const uuid = String(o.uuid || '');
    if (!uuid || tombOf(uuid) > 0) continue;
    const end = jnum(o.end_ms, 0);
    if (end <= 0) continue;
    const start = Math.min(jnum(o.start_ms, end), end);
    const upd = jnum(o.updated_ms, end || now);
    const local = usageByUuid.get(uuid);
    if (!local) {
      const u = {
        id: allocId(), uuid,
        device: String(o.device || ''),
        deviceName: String(o.device_name || ''),
        day: String(o.day || dayKeyOf(start)),
        pkg: String(o.pkg || ''),
        label: String(o.label || o.pkg || ''),
        startMs: start, endMs: end,
        updatedMs: upd,
        rev: jnum(o.rev, 1), revDev: String(o.rev_dev || '')
      };
      data.appUsage.push(u);
      usageByUuid.set(uuid, u);
      added++;
    } else if (end > jnum(local.endMs, 0)) {
      local.endMs = end;
      if (!jnum(local.startMs, 0) || start < jnum(local.startMs, 0)) local.startMs = start;
      local.updatedMs = Math.max(jnum(local.updatedMs, 0), upd);
      local.rev = jnum(o.rev, local.rev || 1);
      local.revDev = String(o.rev_dev || local.revDev || '');
      if (o.label) local.label = String(o.label);
      if (o.device_name) local.deviceName = String(o.device_name);
      updated++;
    }
  }

  data.nextId = Math.max(jnum(data.nextId, 1), nextId);
  // 清理过旧墓碑（保留 90 天）
  const pruneBefore = now - 90 * 86400000;
  if (tombstones.some(t => (t.deletedMs || 0) < pruneBefore)) {
    data.tombstones = tombstones.filter(t => (t.deletedMs || 0) >= pruneBefore);
  }
  return { added, updated, removed, message: `同步完成：新增 ${added} 条，更新 ${updated} 条` + (removed > 0 ? `，删除 ${removed} 条` : '') };
}

/** 电脑端被删除的 uuid 生成墓碑（渲染层保存时由主进程 diff 调用） */
function addDiffTombstones(before, after, now = Date.now()) {
  if (!before || !after) return 0;
  const tombs = Array.isArray(after.tombstones) ? after.tombstones : (after.tombstones = []);
  const seen = new Set(tombs.map(t => t.uuid));
  let added = 0;
  const add = (uuid, kind) => {
    if (!uuid || seen.has(uuid)) return;
    seen.add(uuid);
    tombs.push({ uuid, kind, deletedMs: now });
    added++;
  };
  const beforeTasks = new Map((before.tasks || []).map(t => [t.uuid, t]));
  for (const t of beforeTasks.values()) {
    if (!(after.tasks || []).some(x => x.uuid === t.uuid)) add(t.uuid, 'task');
  }
  const beforeNotes = new Map((before.notes || []).map(n => [n.uuid, n]));
  const afterNoteUuids = new Set((after.notes || []).map(n => n.uuid));
  const beforeAtts = new Map();
  for (const n of before.notes || []) beforeAtts.set(n.uuid, n);
  for (const n of beforeNotes.values()) {
    if (!afterNoteUuids.has(n.uuid)) add(n.uuid, 'note');
    for (const a of n.attachments || []) {
      const afterNote = (after.notes || []).find(x => x.uuid === n.uuid);
      if (!afterNote || !(afterNote.attachments || []).some(x => x.uuid === a.uuid)) add(a.uuid, 'note_file');
    }
  }
  const afterAttUuids = new Set();
  for (const n of after.notes || []) for (const a of n.attachments || []) afterAttUuids.add(a.uuid);
  for (const n of beforeNotes.values()) for (const a of n.attachments || []) if (!afterAttUuids.has(a.uuid)) add(a.uuid, 'note_file');

  const afterDiary = new Set((after.diaries || []).map(d => d.uuid));
  for (const d of before.diaries || []) if (!afterDiary.has(d.uuid)) add(d.uuid, 'diary');
  const afterDiaryMedia = new Set((after.diaryMedia || []).map(m => m.uuid));
  for (const m of before.diaryMedia || []) if (!afterDiaryMedia.has(m.uuid)) add(m.uuid, 'diary_media');

  const afterSess = new Set((after.sessions || []).map(x => x.uuid));
  for (const s of before.sessions || []) if (!afterSess.has(s.uuid)) add(s.uuid, 'session');
  const afterRec = new Set((after.records || []).map(x => x.uuid));
  for (const r of before.records || []) if (!afterRec.has(r.uuid)) add(r.uuid, 'record');
  return added;
}

function missingNoteFiles(data, deps = {}) {
  const exists = deps.existsSync || fs.existsSync;
  const out = [];
  for (const n of data.notes || []) {
    for (const a of n.attachments || []) {
      if (!a.uuid) continue;
      if (a.pending || !a.path || !exists(a.path)) out.push(a);
    }
  }
  return out;
}

function diaryMediaPath(mediaDir, uuid) {
  const safe = String(uuid || '').replace(/[^a-zA-Z0-9_-]/g, '_');
  return path.join(mediaDir || '.', safe + '.bin');
}

function missingDiaryMedia(data, mediaDir, deps = {}) {
  const exists = deps.existsSync || fs.existsSync;
  const out = [];
  for (const m of data.diaryMedia || []) {
    if (!m.uuid) continue;
    const p = diaryMediaPath(mediaDir, m.uuid);
    if (!exists(p)) out.push(m);
  }
  return out;
}

// ---------------- 网络 / 发现 / 后台同步 ----------------

function httpRequest({ host, port, path: p = '/', method = 'GET', headers = {}, body = null, timeout = 5000 }) {
  return new Promise((resolve, reject) => {
    let done = false;
    const fail = (e) => { if (!done) { done = true; reject(e); } };
    const req = http.request({ host, port, path: p, method, headers, agent: false }, (res) => {
      const chunks = [];
      let size = 0;
      res.on('data', (c) => { size += c.length; if (size > MAX_FILE + 8 * 1024 * 1024) { req.destroy(new Error('response too large')); return; } chunks.push(c); });
      res.on('end', () => { if (!done) { done = true; resolve({ statusCode: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }); } });
      res.on('error', fail);
    });
    req.on('error', fail);
    req.setTimeout(timeout, () => { req.destroy(new Error('timeout')); });
    if (body) req.write(body);
    req.end();
  });
}

function parsePeerAddresses(text) {
  const out = [];
  for (const raw of String(text || '').split(/[\s,;]+/)) {
    const s = raw.trim();
    if (!s) continue;
    let m = /^(\d{1,3}(?:\.\d{1,3}){3})(?::(\d{1,5}))?$/.exec(s);
    if (!m) continue;
    const port = m[2] ? Number(m[2]) : HTTP_PORT;
    if (port > 0 && port < 65536) out.push({ ip: m[1], port });
  }
  return out;
}
function isPrivateIp(ip) {
  const p = String(ip || '').split('.').map(Number);
  if (p.length !== 4 || p.some(x => !Number.isFinite(x))) return false;
  return p[0] === 10 || (p[0] === 172 && p[1] >= 16 && p[1] <= 31) || (p[0] === 192 && p[1] === 168);
}
function netmaskToBroadcast(ip, mask) {
  try {
    const ipn = ip.split('.').reduce((a, b) => ((a << 8) | Number(b)) >>> 0, 0);
    const mn = mask.split('.').reduce((a, b) => ((a << 8) | Number(b)) >>> 0, 0);
    const b = ((ipn & mn) | (~mn >>> 0)) >>> 0;
    return [(b >>> 24) & 255, (b >>> 16) & 255, (b >>> 8) & 255, b & 255].join('.');
  } catch (_) { return null; }
}
function fmtHM(ms) {
  const d = new Date(ms);
  return String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0');
}
function fmtDeviceTime(ms) {
  const d = new Date(ms);
  return (d.getMonth() + 1) + '月' + d.getDate() + '日 ' + fmtHM(ms);
}

class SyncEngine {
  constructor(opts) {
    this.loadData = opts.loadData;
    this.saveMergedData = opts.saveMergedData;
    this.onStatus = opts.onStatus || (() => {});
    this.dataDir = opts.dataDir;
    this.attachDir = opts.attachDir;
    this.mediaDir = opts.mediaDir || (opts.dataDir ? path.join(opts.dataDir, 'diary_media') : '');
    this.stateFile = path.join(this.dataDir, 'sync-state.json');
    this.state = this.loadStateFile();
    this.config = { enabled: false, pairCode: '', deviceName: '电脑', deviceTag: '', manualPeer: '' };
    this.running = false;
    this.portBusy = false;
    this.udpBusy = false;
    this.server = null;
    this.udp = null;
    this.beatTimer = null;
    this.nudgeTimer = null;
    this.initTimer = null;
    this.busy = false;
    this.pending = null;
    this.scanBusy = false;
    this.lastSync = jnum(this.state.lastSyncAt, 0);
    this.lastMessage = '';
    this.lastMessageAt = 0;
    this.blockedMessage = '';
    this.queue = Promise.resolve();
    this.peers = new Map();
    this.fullThisRound = false;
  }

  loadStateFile() {
    try {
      if (fs.existsSync(this.stateFile)) {
        const s = JSON.parse(fs.readFileSync(this.stateFile, 'utf8'));
        return Object.assign({ lastSyncAt: 0, syncMark: 0, lastFullSyncAt: 0, knownPeers: [], devices: [] }, s);
      }
    } catch (_) {}
    return { lastSyncAt: 0, syncMark: 0, lastFullSyncAt: 0, knownPeers: [], devices: [] };
  }
  saveStateFile() {
    try {
      fs.mkdirSync(this.dataDir, { recursive: true });
      fs.writeFileSync(this.stateFile, JSON.stringify(this.state, null, 2), 'utf8');
    } catch (_) {}
  }

  /** 记录连接过的设备：同 id 合并连接方式并更新上次连接时间 */
  rememberDevice(id, name, kind, at) {
    if (!id) return;
    const ts = at || Date.now();
    const list = Array.isArray(this.state.devices) ? this.state.devices.slice() : [];
    const old = list.find((d) => d && d.id === id) || null;
    const kinds = new Set();
    if (old && old.kind) String(old.kind).split(' / ').forEach((k) => { if (k.trim()) kinds.add(k.trim()); });
    kinds.add(kind || 'WiFi');
    const cleanName = String(name || '').trim().slice(0, 32) || (old && old.name) || '局域网设备';
    const next = {
      id,
      name: cleanName,
      kind: [...kinds].join(' / '),
      lastAt: Math.max(ts, old ? Number(old.lastAt) || 0 : 0)
    };
    const rest = list.filter((d) => d && d.id !== id);
    rest.push(next);
    rest.sort((a, b) => (Number(b.lastAt) || 0) - (Number(a.lastAt) || 0));
    this.state.devices = rest.slice(0, 24);
  }

  // 串行化所有「读数据 → 合并 → 写盘」，避免和服务端请求互相覆盖
  enqueue(fn) {
    const run = this.queue.then(fn, fn);
    this.queue = run.then(() => {}, () => {});
    return run;
  }

  localIp() {
    try {
      const nis = os.networkInterfaces();
      const all = [];
      for (const name of Object.keys(nis)) {
        for (const ni of nis[name] || []) {
          const fam = typeof ni.family === 'string' ? ni.family : (ni.family === 4 ? 'IPv4' : '');
          if (fam !== 'IPv4' || ni.internal) continue;
          all.push(ni.address);
        }
      }
      return all.find(isPrivateIp) || all[0] || null;
    } catch (_) { return null; }
  }
  subnetBroadcasts() {
    const out = new Set();
    try {
      const nis = os.networkInterfaces();
      for (const name of Object.keys(nis)) {
        for (const ni of nis[name] || []) {
          const fam = typeof ni.family === 'string' ? ni.family : (ni.family === 4 ? 'IPv4' : '');
          if (fam !== 'IPv4' || ni.internal) continue;
          const b = netmaskToBroadcast(ni.address, ni.netmask);
          if (b) out.add(b);
        }
      }
    } catch (_) {}
    return [...out];
  }
  subnetHosts(ip) {
    const p = String(ip || '').split('.');
    if (p.length !== 4) return [];
    const base = p[0] + '.' + p[1] + '.' + p[2] + '.';
    const out = [];
    for (let i = 1; i <= 254; i++) out.push({ ip: base + i, port: HTTP_PORT });
    return out;
  }

  applyConfig(data) {
    const sc = (data && data.settings && data.settings.sync) || {};
    const prev = this.config;
    const next = {
      enabled: !!sc.enabled,
      pairCode: /^\d{4}$/.test(String(sc.pairCode || '')) ? String(sc.pairCode) : prev.pairCode,
      deviceName: String(sc.deviceName || '电脑').trim().slice(0, 20) || '电脑',
      deviceTag: /^\d{6}$/.test(String(sc.deviceTag || '')) ? String(sc.deviceTag) : prev.deviceTag,
      manualPeer: String(sc.manualPeer || '')
    };
    this.config = next;
    if (next.enabled && !this.running) {
      this.start();
    } else if (!next.enabled && this.running) {
      this.stop();
    } else if (this.running) {
      const codeChanged = prev.pairCode !== next.pairCode || prev.deviceTag !== next.deviceTag;
      const manualChanged = prev.manualPeer !== next.manualPeer;
      if (codeChanged) {
        this.peers.clear();
        this.broadcastSelf();
        this.setMessage('配对码已更新，正在重新发现设备…');
      } else if (manualChanged) {
        this.probeHints().then(found => { if (found.length) this.nudge(true); });
      }
      this.emit();
    }
  }

  start() {
    if (this.running) return;
    if (!this.config.pairCode) this.config.pairCode = genPairCode();
    if (!this.config.deviceTag) this.config.deviceTag = genDeviceTag();
    this.running = true;
    this.portBusy = false;
    this.udpBusy = false;
    this.startHttp();
    this.startUdp();
    this.startBeat();
    this.setMessage('局域网同步已开启 · 本机 ' + (this.localIp() || '?'));
    this.initTimer = setTimeout(() => {
      this.initTimer = null;
      if (!this.running) return;
      if (this.peers.size === 0) {
        this.probeHints().then((found) => {
          if (found.length) { this.nudge(true); return; }
          if (this.running && this.peers.size === 0 && String(process.env.YIRI_SYNC_SKIP_SCAN || '') !== '1') {
            this.scanNow(true);
          }
        });
      }
    }, 1600);
  }

  stop() {
    if (!this.running) return;
    this.running = false;
    clearTimeout(this.initTimer); this.initTimer = null;
    clearTimeout(this.nudgeTimer); this.nudgeTimer = null;
    clearInterval(this.beatTimer); this.beatTimer = null;
    try { if (this.server) this.server.close(); } catch (_) {}
    try { if (this.udp) this.udp.close(); } catch (_) {}
    this.server = null; this.udp = null;
    this.peers.clear();
    this.busy = false; this.pending = null;
    this.setMessage('局域网同步已关闭');
  }

  setMessage(msg) {
    this.lastMessage = msg || '';
    this.lastMessageAt = Date.now();
    this.emit();
  }
  emit() {
    try { this.onStatus(this.snapshot()); } catch (_) {}
  }
  statusText() {
    if (!this.config.enabled) return '未开启';
    if (!this.running) return '未开启';
    if (this.portBusy) return '端口被占用（' + HTTP_PORT + '）';
    if (this.blockedMessage) return '版本不兼容';
    const n = this.peers.size;
    const when = this.lastSync ? fmtHM(this.lastSync) : '还没同步过';
    if (n === 0) return '未发现对方' + (this.lastSync ? ' · ' + when : '');
    return '在线 ' + n + ' 台 · 上次 ' + when;
  }
  detailText() {
    const ip = this.localIp() || '?';
    const list = [...this.peers.keys()];
    const lines = [];
    lines.push('本机地址：' + ip + ':' + HTTP_PORT);
    lines.push('本机版本：v' + APP_VERSION + ' · 同步协议 v' + SYNC_VERSION);
    lines.push('配对码：' + (this.config.pairCode || '—'));
    lines.push('已发现：' + (list.length ? list.join('、') : '（还没有）'));
    if (this.config.manualPeer && this.config.manualPeer.trim()) lines.push('手动地址：' + this.config.manualPeer.trim());
    if (this.portBusy) lines.push('HTTP 端口被占用');
    if (this.udpBusy) lines.push('UDP 发现端口被占用');
    return lines.join('\n');
  }
  snapshot() {
    return {
      enabled: !!this.config.enabled,
      running: this.running,
      portBusy: this.portBusy,
      udpBusy: this.udpBusy,
      pairCode: this.config.pairCode,
      deviceName: this.config.deviceName,
      localIp: this.localIp(),
      peers: [...this.peers.keys()],
      lastSyncAt: this.lastSync,
      busy: this.busy,
      statusText: this.statusText(),
      detailText: this.detailText(),
      appVersion: APP_VERSION,
      syncVersion: SYNC_VERSION,
      devices: (Array.isArray(this.state.devices) ? this.state.devices : []).map((d) => ({
        id: String(d.id || ''),
        name: String(d.name || '局域网设备'),
        kind: String(d.kind || 'WiFi'),
        lastAt: Number(d.lastAt) || 0,
        timeText: d.lastAt ? fmtDeviceTime(d.lastAt) : '还没连接过'
      })),
      warning: this.blockedMessage || '',
      message: this.blockedMessage ? '' : ((Date.now() - this.lastMessageAt < 8000) ? this.lastMessage : '')
    };
  }

  // ---------------- HTTP 服务端 ----------------
  startHttp() {
    try {
      const server = http.createServer((req, res) => {
        this.handleHttp(req, res).catch((e) => {
          try { res.writeHead(500, { 'Content-Type': 'text/plain' }); res.end('err'); } catch (_) {}
        });
      });
      server.on('error', (e) => {
        if (e && e.code === 'EADDRINUSE') {
          this.portBusy = true;
          this.setMessage('端口被占用，重启软件再试');
        } else {
          this.setMessage('同步服务启动失败：' + (e && e.message ? e.message : '未知'));
        }
      });
      server.listen(HTTP_PORT, '0.0.0.0', () => {
        this.portBusy = false;
        this.emit();
      });
      this.server = server;
    } catch (e) {
      this.portBusy = true;
    }
  }

  readBody(req, max = MAX_FILE + 8 * 1024 * 1024) {
    return new Promise((resolve, reject) => {
      const chunks = [];
      let size = 0;
      req.on('data', (c) => {
        size += c.length;
        if (size > max) { reject(new Error('body too large')); req.destroy(); return; }
        chunks.push(c);
      });
      req.on('end', () => resolve(Buffer.concat(chunks)));
      req.on('error', reject);
    });
  }

  respond(res, code, body, contentType = 'application/json; charset=utf-8') {
    const b = Buffer.isBuffer(body) ? body : Buffer.from(String(body == null ? '' : body), 'utf8');
    try {
      res.writeHead(code, {
        'Content-Type': contentType,
        'Content-Length': b.length,
        'Connection': 'close'
      });
      res.end(b);
    } catch (_) {}
  }

  async handleHttp(req, res) {
    let u;
    try { u = new URL(req.url, 'http://localhost'); } catch (_) { return this.respond(res, 400, 'bad'); }
    const code = String(req.headers['x-yiri-code'] || '');
    if (code !== this.config.pairCode) return this.respond(res, 403, 'code');
    const p = u.pathname;

    if (p.startsWith('/ping')) {
      return this.respond(res, 200, 'ok');
    }
    if (p.startsWith('/version')) {
      return this.respond(res, 200, JSON.stringify(localSyncMeta(this.config.deviceName, this.config.deviceTag)));
    }
    if (p.startsWith('/file')) {
      const id = u.searchParams.get('u') || '';
      const data = this.loadData();
      const found = findAttachment(data, id);
      let fp = found && found.att.path && fs.existsSync(found.att.path) ? found.att.path : '';
      if (!fp && id && (data.diaryMedia || []).some(m => m.uuid === id)) {
        const mp = diaryMediaPath(this.mediaDir, id);
        if (fs.existsSync(mp)) fp = mp;
      }
      if (!fp) return this.respond(res, 404, 'no');
      try {
        const st = fs.statSync(fp);
        if (st.size <= 0 || st.size >= MAX_FILE) return this.respond(res, 404, 'no');
        const b = fs.readFileSync(fp);
        return this.respond(res, 200, b, 'application/octet-stream');
      } catch (_) { return this.respond(res, 404, 'no'); }
    }
    if (p.startsWith('/sync')) {
      let body;
      try { body = await this.readBody(req); } catch (_) { return this.respond(res, 413, 'too large'); }
      const text = body.toString('utf8');
      let inc = null;
      let parsedAny = null;
      if (text.trim().startsWith('{')) {
        try {
          parsedAny = JSON.parse(text);
          if (parsedAny && Array.isArray(parsedAny.tasks)) inc = parsedAny;
        } catch (_) {}
      }
      // 合并前先核对版本 / 能力：不兼容就不写库、不回传数据
      const headMeta = peerMetaFromHeaders(req.headers);
      const bodyMeta = parsedAny ? peerMetaFromJson(parsedAny) : null;
      const peer = !headMeta.legacy ? headMeta : (bodyMeta || peerMetaFromJson(null));
      const compat = checkSyncCompat(peer);
      if (!compat.ok) {
        this.blockedMessage = compat.message;
        this.lastMessage = compat.message;
        this.lastMessageAt = Date.now();
        this.emit();
        return this.respond(res, 409, syncErrorJson(compat));
      }
      const sinceHead = req.headers['x-yiri-since'];
      let reqSince = null;
      if (sinceHead !== undefined && String(sinceHead).trim() !== '') {
        const n = Number(sinceHead);
        if (Number.isFinite(n) && n >= 0) reqSince = n;
      }
      const peerIp = String((req.socket && req.socket.remoteAddress) || '').replace(/^::ffff:/, '');
      try {
        const result = await this.enqueue(() => {
          let data = this.loadData();
          let merged = null;
          if (inc) {
            merged = mergeSyncJson(data, inc, {
              attachDir: this.attachDir,
              mediaDir: this.mediaDir,
              pathForAttachment: (uuid, name, mime) => attachmentPathForIncoming(this.attachDir, uuid, name, mime),
              deleteFile: (p) => { try { if (p && fs.existsSync(p)) fs.unlinkSync(p); } catch (_) {} },
              deleteMediaFile: (uuid) => { try { const mp = diaryMediaPath(this.mediaDir, uuid); if (fs.existsSync(mp)) fs.unlinkSync(mp); } catch (_) {} }
            });
            data = this.saveMergedData(data);
            this.blockedMessage = '';
          }
          const since = reqSince != null ? reqSince : (this.state.syncMark > 0 ? Math.max(0, this.state.syncMark - SYNC_SLACK) : 0);
          const out = exportSyncJson(data, since);
          return { out, merged };
        });
        if (inc) {
          this.lastSync = Date.now();
          this.state.lastSyncAt = this.lastSync;
          const pName = String(peer.deviceName || '').trim() || (peerIp ? '局域网设备（' + peerIp + '）' : '局域网设备');
          this.rememberDevice('dev:' + (peer.deviceTag || 'wifi:' + peerIp), pName, 'WiFi', this.lastSync);
          this.saveStateFile();
          if (result.merged && result.merged.added + result.merged.updated + result.merged.removed > 0) {
            this.lastMessage = result.merged.message;
            this.lastMessageAt = Date.now();
          }
        }
        this.respond(res, 200, JSON.stringify(result.out));
        if (peerIp && peerIp !== '127.0.0.1' && peerIp !== '::1') {
          setImmediate(() => { this.pullMissingFiles(peerIp, HTTP_PORT).catch(() => {}); });
        } else if (peerIp) {
          setImmediate(() => { this.pullMissingFiles(peerIp, HTTP_PORT).catch(() => {}); });
        }
        this.emit();
        return;
      } catch (e) {
        if (e && e.code === 'SYNC_UPDATE_REQUIRED') {
          this.blockedMessage = e.message;
          this.lastMessage = e.message;
          this.lastMessageAt = Date.now();
          this.emit();
          return this.respond(res, 409, syncErrorJson(e.compat || checkSyncCompat(null)));
        }
        return this.respond(res, 500, 'err');
      }
    }
    return this.respond(res, 404, 'no');
  }

  // ---------------- UDP 发现 ----------------
  startUdp() {
    try {
      const udp = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      udp.on('error', (e) => {
        this.udpBusy = true;
        this.setMessage('UDP 端口被占用，可手动填对方地址');
      });
      udp.on('message', (msg, rinfo) => this.onUdpMessage(msg, rinfo));
      udp.bind(UDP_PORT, '0.0.0.0', () => {
        this.udpBusy = false;
        try { udp.setBroadcast(true); } catch (_) {}
        try { udp.setMulticastTTL(1); udp.setMulticastLoopback(true); } catch (_) {}
        try { udp.addMembership(GROUP); } catch (_) {}
        try {
          const nis = os.networkInterfaces();
          for (const name of Object.keys(nis)) {
            for (const ni of nis[name] || []) {
              const fam = typeof ni.family === 'string' ? ni.family : (ni.family === 4 ? 'IPv4' : '');
              if (fam === 'IPv4' && !ni.internal) { try { udp.addMembership(GROUP, ni.address); } catch (_) {} }
            }
          }
        } catch (_) {}
        this.broadcastSelf();
        this.emit();
      });
      this.udp = udp;
    } catch (e) {
      this.udpBusy = true;
    }
  }

  onUdpMessage(msg, rinfo) {
    const txt = msg.toString('utf8');
    const f = txt.split('|');
    if (f.length < 4) return;
    const magic = f[0];
    if (magic !== MAGIC && magic !== MAGIC2) return;
    const port = Number(f[1]) || HTTP_PORT;
    const code = f[2];
    const tag = f[3];
    if (tag === this.config.deviceTag) return;
    if (code !== this.config.pairCode) return;
    const ip = String(rinfo.address || '').replace(/^::ffff:/, '');
    if (!ip) return;
    const isNew = !this.peers.has(ip);
    this.peers.set(ip, { lastSeen: Date.now(), port });
    this.rememberPeer(ip, port);
    if (magic === MAGIC) this.replyHello(rinfo.address);
    if (isNew) {
      this.lastMessage = '发现设备 ' + ip + '，正在同步…';
      this.lastMessageAt = Date.now();
      this.emit();
      this.nudge(true);
    } else {
      this.emit();
    }
  }

  replyHello(address) {
    if (!this.udp || !address) return;
    try {
      const msg = `${MAGIC2}|${HTTP_PORT}|${this.config.pairCode}|${this.config.deviceTag}`;
      const data = Buffer.from(msg, 'utf8');
      this.udp.send(data, UDP_PORT, address, () => {});
    } catch (_) {}
  }

  broadcastSelf() {
    if (!this.udp) return;
    const msg = `${MAGIC}|${HTTP_PORT}|${this.config.pairCode}|${this.config.deviceTag}`;
    const data = Buffer.from(msg, 'utf8');
    const targets = new Set();
    targets.add('255.255.255.255');
    targets.add(GROUP);
    for (const b of this.subnetBroadcasts()) targets.add(b);
    for (const m of parsePeerAddresses(this.config.manualPeer)) {
      if (m.port === HTTP_PORT) targets.add(m.ip);
    }
    for (const ip of targets) {
      try { this.udp.send(data, UDP_PORT, ip, () => {}); } catch (_) {}
    }
  }

  rememberPeer(ip, port) {
    if (!ip) return;
    const key = port === HTTP_PORT ? ip : ip + ':' + port;
    const list = Array.isArray(this.state.knownPeers) ? this.state.knownPeers : [];
    if (!list.includes(key)) {
      list.push(key);
      this.state.knownPeers = list.slice(-8);
      this.saveStateFile();
    }
  }
  knownPeerList() {
    return parsePeerAddresses((this.state.knownPeers || []).join(','));
  }
  manualPeerList() {
    return parsePeerAddresses(this.config.manualPeer);
  }
  candidateHints() {
    const out = [];
    const seen = new Set();
    const add = (ip, port) => {
      if (!ip) return;
      const k = ip + ':' + port;
      if (seen.has(k)) return;
      seen.add(k);
      out.push({ ip, port });
    };
    for (const m of this.manualPeerList()) add(m.ip, m.port);
    for (const m of this.knownPeerList()) add(m.ip, m.port);
    for (const ip of ['192.168.43.1', '172.20.10.1', '192.168.42.1', '192.168.137.1', '10.42.0.1']) add(ip, HTTP_PORT);
    return out;
  }

  probe(ip, port, timeout = 700) {
    return httpRequest({
      host: ip, port, path: '/ping', method: 'GET',
      headers: { 'X-Yiri-Code': this.config.pairCode }, timeout
    }).then(r => r.statusCode === 200 || r.statusCode === 403 ? r.statusCode : 0).catch(() => 0);
  }

  async probeAll(list, concurrency = 16) {
    const uniq = [];
    const seen = new Set();
    for (const it of list) {
      const k = it.ip + ':' + it.port;
      if (seen.has(k)) continue;
      seen.add(k);
      uniq.push(it);
    }
    const found = [];
    let idx = 0;
    const workers = Array.from({ length: Math.min(concurrency, uniq.length || 1) }, async () => {
      while (idx < uniq.length) {
        const cur = uniq[idx++];
        const st = await this.probe(cur.ip, cur.port, 700);
        if (st === 200) {
          this.peers.set(cur.ip, { lastSeen: Date.now(), port: cur.port });
          this.rememberPeer(cur.ip, cur.port);
          found.push(cur);
        }
      }
    });
    await Promise.all(workers);
    return found;
  }

  async probeHints() {
    if (!this.running) return [];
    const list = this.candidateHints();
    const mine = this.localIp();
    const filtered = list.filter(x => !(x.ip === mine && x.port === HTTP_PORT));
    const found = await this.probeAll(filtered, 12);
    if (found.length) this.emit();
    return found;
  }

  async scanNow(deep = false) {
    if (!this.running || this.scanBusy) return;
    this.scanBusy = true;
    try {
      this.setMessage('正在本网段里找对方…');
      const hints = await this.probeHints();
      if (hints.length) {
        this.lastMessage = '找到 ' + hints.length + ' 台，正在同步…';
        this.lastMessageAt = Date.now();
        this.emit();
        this.nudge(true);
        return;
      }
      if (deep && String(process.env.YIRI_SYNC_SKIP_SCAN || '') !== '1') {
        const mine = this.localIp();
        const hosts = mine ? this.subnetHosts(mine).filter(x => x.ip !== mine) : [];
        const found = await this.probeAll(hosts, 24);
        if (found.length) {
          this.lastMessage = '找到 ' + found.length + ' 台，正在同步…';
          this.lastMessageAt = Date.now();
          this.emit();
          this.nudge(true);
          return;
        }
      }
      if (this.peers.size === 0) this.setMessage('没扫到对方（本机 ' + (this.localIp() || '?') + '），可以手动填对方 IP');
    } finally {
      this.scanBusy = false;
    }
  }

  startBeat() {
    clearInterval(this.beatTimer);
    this.beatTimer = setInterval(() => {
      if (!this.running) return;
      this.broadcastSelf();
      const now = Date.now();
      let changed = false;
      for (const [ip, info] of [...this.peers.entries()]) {
        if (now - (info.lastSeen || 0) > PEER_TTL) { this.peers.delete(ip); changed = true; }
      }
      if (changed) this.emit();
      if (this.peers.size > 0 && now - this.lastSync > HEARTBEAT_GAP) this.nudge(false);
    }, 4000);
  }

  // ---------------- 客户端同步 ----------------
  computeClientSince(data, forceFull) {
    const mark = jnum(this.state.syncMark, 0);
    const now = Date.now();
    const empty = maxUpdatedMs(data) <= 0;
    const needFull = !!forceFull || mark <= 0 || empty || (now - jnum(this.state.lastFullSyncAt, 0) > FULL_GAP);
    this.fullThisRound = needFull;
    return needFull ? 0 : Math.max(0, mark - SYNC_SLACK);
  }

  nudge(wakePeer = true) {
    if (!this.running) return;
    clearTimeout(this.nudgeTimer);
    this.nudgeTimer = setTimeout(() => {
      this.nudgeTimer = null;
      this.startSync(false, wakePeer);
    }, NUDGE_DELAY);
  }

  startSync(forceFull, wakePeer = true) {
    if (!this.running) return;
    if (this.busy) {
      this.pending = this.pending || { forceFull: false, wakePeer: false };
      this.pending.forceFull = this.pending.forceFull || !!forceFull;
      this.pending.wakePeer = this.pending.wakePeer || !!wakePeer;
      return;
    }
    this.busy = true;
    this.emit();
    (async () => {
      try { await this.doSyncRound(forceFull, wakePeer); }
      catch (e) { this.setMessage('同步失败：' + (e && e.message ? e.message : '网络异常')); }
      finally {
        this.busy = false;
        const pend = this.pending; this.pending = null;
        this.emit();
        if (pend && this.running) this.startSync(pend.forceFull, pend.wakePeer);
      }
    })();
  }

  syncNow() {
    if (!this.running) return false;
    this.startSync(true, true);
    if (!this.scanBusy) this.scanNow(true);
    return true;
  }

  async doSyncRound(forceFull, wakePeer) {
    if (!this.running) return;
    let targets = [];
    const seen = new Set();
    const addTarget = (ip, port) => {
      const k = ip + ':' + port;
      if (seen.has(k)) return;
      seen.add(k);
      targets.push({ ip, port });
    };
    for (const [ip, info] of this.peers.entries()) addTarget(ip, info.port || HTTP_PORT);
    for (const m of this.manualPeerList()) addTarget(m.ip, m.port);
    for (const m of this.knownPeerList()) addTarget(m.ip, m.port);

    if ((wakePeer || targets.length === 0) && this.running) {
      const found = await this.probeHints();
      for (const m of found) addTarget(m.ip, m.port);
    }
    if (targets.length === 0 && wakePeer && this.running) {
      const mine = this.localIp();
      const hintsFound = await this.probeHints();
      for (const m of hintsFound) addTarget(m.ip, m.port);
      if (targets.length === 0 && mine && String(process.env.YIRI_SYNC_SKIP_SCAN || '') !== '1') {
        this.lastMessage = '正在本网段里找对方…';
        this.lastMessageAt = Date.now();
        this.emit();
        const found = await this.probeAll(this.subnetHosts(mine).filter(x => x.ip !== mine), 24);
        for (const m of found) addTarget(m.ip, m.port);
      }
    }
    if (targets.length === 0) {
      this.setMessage('未发现对方');
      return;
    }
    let ok = 0, codeErr = false, failCount = 0, versionCount = 0, versionMsg = '';
    for (const t of targets) {
      if (!this.running) break;
      const r = await this.syncWithPeer(t.ip, t.port, forceFull);
      if (r.ok) ok++;
      else if (r.error === 'code') codeErr = true;
      else if (r.error === 'version') { versionCount++; versionMsg = r.message || versionMsg; }
      else failCount++;
    }
    if (versionCount > 0 && versionMsg) {
      this.blockedMessage = versionMsg;
      this.lastMessage = versionMsg;
      this.lastMessageAt = Date.now();
      this.emit();
    }
    if (ok > 0) {
      this.lastSync = Date.now();
      this.state.lastSyncAt = this.lastSync;
      this.saveStateFile();
      if (versionCount > 0) {
        this.setMessage('已同步（' + ok + ' 台）；' + versionCount + ' 台版本不兼容');
      } else {
        this.blockedMessage = '';
        this.setMessage('已同步（' + ok + ' 台）');
      }
    } else if (versionCount > 0) {
      this.setMessage(versionMsg || '版本不兼容，需先更新后再同步');
    } else if (codeErr) {
      this.setMessage('配对码不一致');
    } else if (failCount > 0) {
      this.setMessage('找到 ' + targets.length + ' 台但连不上');
    } else {
      this.setMessage('未发现对方');
    }
  }

  async syncWithPeer(ip, port, forceFull) {
    let data0;
    try { data0 = this.loadData(); } catch (_) { return { ok: false, error: 'data' }; }
    // 先握手看版本：对方太旧或太新都直接拦住，连数据都不发过去
    let peerMeta = peerMetaFromJson(null);
    try {
      const vr = await httpRequest({
        host: ip, port, path: '/version', method: 'GET',
        headers: { 'X-Yiri-Code': this.config.pairCode, 'Connection': 'close' },
        timeout: 4000
      });
      if (vr.statusCode === 403) return { ok: false, error: 'code' };
      if (vr.statusCode === 200) {
        let vj = null;
        try { vj = JSON.parse(vr.body.toString('utf8')); } catch (_) {}
        if (vj) peerMeta = peerMetaFromJson(vj);
      } else if (vr.statusCode !== 404) {
        return { ok: false, error: 'http' };
      }
    } catch (e) { return { ok: false, error: 'fail' }; }
    const compat = checkSyncCompat(peerMeta);
    if (!compat.ok) {
      return { ok: false, error: 'version', message: compat.message, needUpdate: compat.needUpdate };
    }
    const since = this.computeClientSince(data0, forceFull);
    const mineText = JSON.stringify(exportSyncJson(data0, since));
    let resp;
    try {
      resp = await httpRequest({
        host: ip, port, path: '/sync', method: 'POST',
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          'Content-Length': Buffer.byteLength(mineText, 'utf8'),
          'X-Yiri-Code': this.config.pairCode,
          'X-Yiri-Since': String(since),
          'X-Yiri-App-Version': APP_VERSION,
          'X-Yiri-Sync-Version': String(SYNC_VERSION),
          'X-Yiri-Sync-Min': String(SYNC_MIN),
          'X-Yiri-Sync-Features': SYNC_FEATURES.join(','),
          'X-Yiri-Sync-Requires': SYNC_REQUIRES.join(','),
          'X-Yiri-Device-Name': encodeURIComponent(this.config.deviceName || '电脑'),
          'X-Yiri-Device-Tag': this.config.deviceTag || '',
          'Connection': 'close'
        },
        body: Buffer.from(mineText, 'utf8'), timeout: 12000
      });
    } catch (e) { return { ok: false, error: 'fail' }; }
    if (resp.statusCode === 403) return { ok: false, error: 'code' };
    if (resp.statusCode === 409 || resp.statusCode === 426) {
      return { ok: false, error: 'version', message: syncErrorMessageOf(resp.body.toString('utf8')) || '版本不兼容，需先更新后再同步' };
    }
    if (resp.statusCode !== 200) return { ok: false, error: 'http' };
    const respText = resp.body.toString('utf8');
    const remoteErr = syncErrorMessageOf(respText);
    if (remoteErr) return { ok: false, error: 'version', message: remoteErr };
    let inc;
    try { inc = JSON.parse(respText); } catch (_) { return { ok: false, error: 'json' }; }
    if (!inc || !Array.isArray(inc.tasks)) return { ok: false, error: 'json' };
    try {
      const result = await this.enqueue(() => {
        const data = this.loadData();
        const m = mergeSyncJson(data, inc, {
          attachDir: this.attachDir,
          pathForAttachment: (uuid, name, mime) => attachmentPathForIncoming(this.attachDir, uuid, name, mime),
          deleteFile: (p) => { try { if (p && fs.existsSync(p)) fs.unlinkSync(p); } catch (_) {} }
        });
        const saved = this.saveMergedData(data);
        return { m, saved };
      });
      this.lastSync = Date.now();
      this.state.lastSyncAt = this.lastSync;
      this.state.syncMark = maxUpdatedMs(result.saved);
      if (this.fullThisRound) this.state.lastFullSyncAt = this.lastSync;
      const rName = String(peerMeta.deviceName || '').trim() || '局域网设备（' + ip + '）';
      this.rememberDevice('dev:' + (peerMeta.deviceTag || 'wifi:' + ip), rName, 'WiFi', this.lastSync);
      this.saveStateFile();
      this.rememberPeer(ip, port);
      await this.pullMissingFiles(ip, port).catch(() => {});
      return { ok: true, merge: result.m };
    } catch (e) {
      if (e && e.code === 'SYNC_UPDATE_REQUIRED') {
        return { ok: false, error: 'version', message: syncErrorMessageOf(JSON.stringify({ sync_error: 'update_required', message: e.message, recipient_message: '版本不兼容：双方的一日 App 版本不一致，不能同步以免数据混乱。请先把两台设备都更新到最新版后再同步。' })) };
      }
      return { ok: false, error: 'merge' };
    }
  }

  async pullMissingFiles(ip, port) {
    if (!this.running) return 0;
    let got = 0;
    const list = missingNoteFiles(this.loadData(), { existsSync: fs.existsSync }).slice(0, 20);
    for (const att of list) {
      let resp;
      try {
        resp = await httpRequest({
          host: ip, port,
          path: '/file?u=' + encodeURIComponent(att.uuid),
          method: 'GET',
          headers: { 'X-Yiri-Code': this.config.pairCode },
          timeout: 30000
        });
      } catch (_) { continue; }
      if (resp.statusCode !== 200 || !resp.body.length) continue;
      try {
        const bytes = resp.body;
        const saved = await this.enqueue(() => {
          const data = this.loadData();
          const found = findAttachment(data, att.uuid);
          if (!found) return false;
          const target = found.att.path || attachmentPathForIncoming(this.attachDir, att.uuid, found.att.name, found.att.mime || mimeFromAttachment(found.att));
          fs.mkdirSync(path.dirname(target), { recursive: true });
          fs.writeFileSync(target, bytes);
          found.att.path = target;
          found.att.size = bytes.length;
          found.att.pending = false;
          this.saveMergedData(data);
          return true;
        });
        if (saved) got++;
      } catch (_) {}
    }
    if (got > 0) {
      this.lastMessage = '已取回 ' + got + ' 个笔记附件';
      this.lastMessageAt = Date.now();
      this.emit();
    }

    // 日记图片：元信息合并后，缺的密文按清单向对方 /file 取
    let gotDiary = 0;
    if (this.mediaDir) {
      try { fs.mkdirSync(this.mediaDir, { recursive: true }); } catch (_) {}
    }
    const dlist = missingDiaryMedia(this.loadData(), this.mediaDir, { existsSync: fs.existsSync }).slice(0, 20);
    for (const m of dlist) {
      let resp;
      try {
        resp = await httpRequest({
          host: ip, port,
          path: '/file?u=' + encodeURIComponent(m.uuid),
          method: 'GET',
          headers: { 'X-Yiri-Code': this.config.pairCode },
          timeout: 30000
        });
      } catch (_) { continue; }
      if (resp.statusCode !== 200 || !resp.body.length) continue;
      try {
        const bytes = resp.body;
        const saved = await this.enqueue(() => {
          const data = this.loadData();
          if (!(data.diaryMedia || []).some(x => x.uuid === m.uuid)) return false;
          const target = diaryMediaPath(this.mediaDir, m.uuid);
          fs.mkdirSync(path.dirname(target), { recursive: true });
          const tmp = target + '.part';
          fs.writeFileSync(tmp, bytes);
          try { fs.renameSync(tmp, target); } catch (_) { fs.writeFileSync(target, bytes); try { fs.unlinkSync(tmp); } catch (_) {} }
          this.saveMergedData(data);
          return true;
        });
        if (saved) gotDiary++;
      } catch (_) {}
    }
    if (gotDiary > 0) {
      this.lastMessage = '已取回 ' + gotDiary + ' 张日记图片';
      this.lastMessageAt = Date.now();
      this.emit();
    }
    return got + gotDiary;
  }

  onLocalDataChanged(saved, before) {
    if (!saved) return;
    const oldC = (before && before.settings && before.settings.sync) || {};
    const newC = (saved.settings && saved.settings.sync) || {};
    const keys = ['enabled', 'pairCode', 'deviceTag', 'deviceName', 'manualPeer'];
    const cfgChanged = keys.some(k => String(oldC[k] == null ? '' : oldC[k]) !== String(newC[k] == null ? '' : newC[k]));
    if (cfgChanged) this.applyConfig(saved);
    if (!before) { if (this.running) this.nudge(true); return; }
    const updChanged = maxUpdatedMs(saved) !== maxUpdatedMs(before);
    const tombChanged = (saved.tombstones || []).length !== (before.tombstones || []).length;
    const countChanged = (saved.tasks || []).length !== (before.tasks || []).length ||
      (saved.notes || []).length !== (before.notes || []).length ||
      (saved.sessions || []).length !== (before.sessions || []).length ||
      (saved.records || []).length !== (before.records || []).length ||
      (saved.diaries || []).length !== (before.diaries || []).length ||
      (saved.diaryMedia || []).length !== (before.diaryMedia || []).length;
    const authChanged = JSON.stringify(saved.diaryAuth || null) !== JSON.stringify(before.diaryAuth || null);
    if (this.running && (updChanged || tombChanged || countChanged || authChanged)) this.nudge(true);
  }
}

module.exports = {
  HTTP_PORT, UDP_PORT, GROUP, MAGIC, MAGIC2, SCHEMA, SYNC_SLACK, FULL_GAP,
  APP_VERSION, SYNC_VERSION, SYNC_MIN, SYNC_FEATURES, SYNC_REQUIRES,
  localSyncMeta, peerMetaFromJson, peerMetaFromHeaders, checkSyncCompat, syncErrorJson, syncErrorMessageOf,
  genUuid, genPairCode, genDeviceTag,
  ensureSyncData,
  exportSyncJson, mergeSyncJson, addDiffTombstones, maxUpdatedMs,
  attachmentPathForIncoming, findAttachment, missingNoteFiles, kindFromMime, mimeFromAttachment,
  diaryMediaPath, missingDiaryMedia,
  parsePeerAddresses, isNewer,
  SyncEngine
};
