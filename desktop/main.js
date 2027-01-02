const { app, BrowserWindow, ipcMain, dialog, shell, Tray, Menu, nativeImage, protocol, net, screen } = require('electron');
const path = require('path');
const fs = require('fs');
const { pathToFileURL } = require('url');
const http = require('http');
const https = require('https');
const diaryCrypto = require('./diary-crypto');
const sync = require('./sync');
const { SyncEngine, ensureSyncData, addDiffTombstones, maxUpdatedMs, exportSyncJson, mergeSyncJson, findAttachment, genUuid } = sync;

const APP_NAME = '一日';
const APP_VERSION = '1.9.1';

protocol.registerSchemesAsPrivileged([
  { scheme: 'yiri-att', privileges: { standard: true, secure: true, supportFetchAPI: true, bypassCSP: true } },
  { scheme: 'yiri-diary', privileges: { standard: true, secure: true, supportFetchAPI: true, bypassCSP: true } }
]);

let mainWin = null;
let floatWin = null;
let tray = null;
let dataDir = '';
let dataFile = '';
let attachDir = '';
let diaryMediaDir = '';
let diaryKey = null;
let floatState = { visible: false };
let syncEngine = null;
let trayBalloonShown = false;

if (process.env.YIRI_USERDATA) {
  try { app.setPath('userData', process.env.YIRI_USERDATA); } catch (e) {}
}

function nowMs() { return Date.now(); }

function defaultData() {
  return {
    version: 1,
    nextId: 1,
    tasks: [],
    notes: [],
    sessions: [],
    records: [],
    appUsage: [],
    diaries: [],
    diaryMedia: [],
    diaryAuth: null,
    tombstones: [],
    timer: null,
    settings: {
      theme: 'navy',
      dayStartHour: 6,
      accent: '#1f6fff',
      floatEnabled: false,
      floatWidth: 380,
      floatOpacity: 0.96,
      overdueAuto: true,
      keepAlive: true,
      autoStart: true,
      sync: { enabled: false, pairCode: '', deviceName: '电脑', deviceTag: '', manualPeer: '' }
    },
    ui: { lastPage: 'todo' }
  };
}

function normalizeData(raw) {
  const d = defaultData();
  if (!raw || typeof raw !== 'object') return d;
  const out = Object.assign(d, raw);
  out.tasks = Array.isArray(out.tasks) ? out.tasks : [];
  out.notes = Array.isArray(out.notes) ? out.notes : [];
  out.sessions = Array.isArray(out.sessions) ? out.sessions : [];
  out.records = Array.isArray(out.records) ? out.records : [];
  out.appUsage = Array.isArray(out.appUsage) ? out.appUsage : [];
  out.diaries = Array.isArray(out.diaries) ? out.diaries : [];
  out.diaryMedia = Array.isArray(out.diaryMedia) ? out.diaryMedia : [];
  out.diaryAuth = raw.diaryAuth && typeof raw.diaryAuth === 'object' ? raw.diaryAuth : null;
  out.settings = Object.assign(d.settings, raw.settings || {});
  if (typeof out.settings.overdueAuto !== 'boolean') out.settings.overdueAuto = true;
  if (typeof out.settings.keepAlive !== 'boolean') out.settings.keepAlive = true;
  if (typeof out.settings.autoStart !== 'boolean') out.settings.autoStart = true;
  out.ui = Object.assign(d.ui, raw.ui || {});
  // 兼容：补齐历史数据里没有的字段
  out.tasks.forEach(t => {
    if (t.marked === undefined) t.marked = false;
    if (t.done === undefined) t.done = false;
    if (t.inTodo === undefined) t.inTodo = 1;
    if (t.flag === undefined) t.flag = 0;
    if (t.isBody === undefined) t.isBody = 0;
    if (t.originId === undefined) t.originId = 0;
    if (t.parentId === undefined) t.parentId = 0;
    if (t.ord === undefined) t.ord = 0;
    if (t.quad === undefined) t.quad = 3;
    if (t.cycle === undefined) t.cycle = 0;
    if (t.cycInto === undefined) t.cycInto = 0;
    if (t.lastDoneMs === undefined) t.lastDoneMs = 0;
    // v1.2.0 起与手机端对齐：待办统一放进 in_todo=1，自由区用 for_day=0 表示；
    // 旧版电脑端自由区用 in_todo=0 表示，这里一次性迁移，避免和手机同步后彼此看不到。
    if (t.isBody !== 1 && t.startMs == null && t.inTodo !== 1) t.inTodo = 1;
  });
  out.notes.forEach(n => {
    if (!Array.isArray(n.attachments)) n.attachments = [];
    if (!n.createdMs) n.createdMs = nowMs();
    if (!n.updatedMs) n.updatedMs = n.createdMs;
  });
  let maxId = 0;
  const scan = arr => arr.forEach(x => { if (typeof x.id === 'number' && x.id > maxId) maxId = x.id; });
  scan(out.tasks); scan(out.notes); scan(out.records); scan(out.sessions); scan(out.appUsage);
  if (!out.nextId || out.nextId <= maxId) out.nextId = maxId + 1;
  out.tombstones = Array.isArray(out.tombstones) ? out.tombstones : [];
  delete out._skipTombstoneOnce;
  ensureSyncData(out);
  return out;
}

function ensurePaths() {
  dataDir = app.getPath('userData');
  dataFile = path.join(dataDir, 'data.json');
  attachDir = path.join(dataDir, 'attachments');
  diaryMediaDir = path.join(dataDir, 'diary_media');
  fs.mkdirSync(dataDir, { recursive: true });
  fs.mkdirSync(attachDir, { recursive: true });
  fs.mkdirSync(diaryMediaDir, { recursive: true });
}

function loadData() {
  try {
    if (fs.existsSync(dataFile)) {
      const raw = JSON.parse(fs.readFileSync(dataFile, 'utf8'));
      return normalizeData(raw);
    }
  } catch (e) {
    try {
      const bad = dataFile + '.bad-' + Date.now();
      if (fs.existsSync(dataFile)) fs.copyFileSync(dataFile, bad);
    } catch (_) {}
  }
  return defaultData();
}

function writeData(data) {
  const norm = normalizeData(data);
  const tmp = dataFile + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(norm, null, 2), 'utf8');
  fs.renameSync(tmp, dataFile);
  return norm;
}

// ---------------- 任务逻辑（供悬浮窗等主进程入口复用） ----------------

function childrenOf(data, parentId) {
  return data.tasks
    .filter(t => t.parentId === parentId && t.flag === 0 && t.isBody === 1)
    .sort((a, b) => (Number(a.done) - Number(b.done)) || (a.ord - b.ord) || (a.createdMs - b.createdMs));
}

function touchSync(data, obj) {
  if (!obj) return;
  const sc = data.settings && data.settings.sync;
  obj.rev = (Number(obj.rev) || 0) + 1;
  obj.updatedMs = nowMs();
  obj.revDev = (sc && sc.deviceTag) || obj.revDev || '';
}

function setMarkedSubtree(data, rootId, marked) {
  const root = data.tasks.find(t => t.id === rootId);
  if (!root) return;
  const walk = t => {
    if (!!t.marked !== !!marked) { t.marked = marked; touchSync(data, t); }
    childrenOf(data, t.id).forEach(walk);
  };
  walk(root);
}

function stopTimerFor(data, taskId) {
  if (!data.timer) return;
  if (taskId && data.timer.taskId !== taskId) return;
  const timer = data.timer;
  const t = data.tasks.find(x => x.id === timer.taskId);
  const elapsed = timer.accumMs + (timer.running ? Math.max(0, nowMs() - timer.startMs) : 0);
  if (t && elapsed >= 1000) {
    const sc = data.settings && data.settings.sync;
    const now = nowMs();
    const s = {
      id: data.nextId++,
      taskId: timer.taskId,
      title: t.title,
      startMs: timer.startedAt || now - elapsed,
      endMs: now,
      durMs: elapsed,
      uuid: genUuid(), rev: 1, revDev: (sc && sc.deviceTag) || '', createdMs: timer.startedAt || now - elapsed, updatedMs: now
    };
    data.sessions.push(s);
  }
  data.timer = null;
}

function toggleCompleteInData(data, taskId) {
  ensureSyncData(data);
  const t = data.tasks.find(x => x.id === taskId);
  if (!t) return false;
  if (t.isBody === 1) {
    // 本体任务的完成入口只在任务条点击后的菜单里，悬浮窗不直接完成本体
    return false;
  }
  const now = nowMs();
  const sc = data.settings && data.settings.sync;
  const target = !t.done;
  t.done = target;
  t.doneAt = target ? now : null;
  touchSync(data, t);
  if (data.timer && data.timer.taskId === t.id) stopTimerFor(data, t.id);
  data.records.push({
    id: data.nextId++,
    kind: target ? 'done' : 'undone',
    taskId: t.id,
    title: t.title,
    ts: now,
    detail: target ? '完成' : '取消完成',
    uuid: genUuid(), rev: 1, revDev: (sc && sc.deviceTag) || '', createdMs: now, updatedMs: now
  });
  // 衍生待办完成 / 取消完成 → 本体标记 / 取消标记（连同子任务）
  if (t.originId && t.originId > 0) {
    const b = data.tasks.find(x => x.id === t.originId && x.isBody === 1);
    if (b) {
      setMarkedSubtree(data, b.id, target);
      if (b.cycle && b.cycle > 0) b.lastDoneMs = target ? now : 0;
    }
  }
  // 完成后移除该任务派生的逾期红色待办（记墓碑，让另一端也删除）
  if (target) {
    const removed = data.tasks.filter(x => x.srcId === t.id && !x.done);
    for (const x of removed) {
      if (x.uuid && !(data.tombstones || []).some(tb => tb.uuid === x.uuid)) {
        data.tombstones.push({ uuid: x.uuid, kind: 'task', deletedMs: now });
      }
    }
    data.tasks = data.tasks.filter(x => !(x.srcId === t.id && !x.done));
  }
  return true;
}

// ---------------- 窗口 ----------------

function showMainWindow() {
  if (!mainWin || mainWin.isDestroyed()) createMainWindow();
  if (mainWin) {
    if (mainWin.isMinimized()) mainWin.restore();
    mainWin.show();
    mainWin.focus();
  }
}


function createMainWindow() {
  const startHidden = process.argv.includes('--hidden') && !process.env.YIRI_SHOT_DIR && !process.env.YIRI_SYNC_SHOT_DIR;
  mainWin = new BrowserWindow({
    width: 1180,
    height: 840,
    minWidth: 980,
    minHeight: 660,
    title: APP_NAME,
    show: !startHidden,
    backgroundColor: '#f3f6fb',
    autoHideMenuBar: true,
    icon: path.join(__dirname, 'assets', 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false
    }
  });
  mainWin.setMenuBarVisibility(false);
  // 输入框右键菜单（剪切 / 复制 / 粘贴 / 全选）
  mainWin.webContents.on('context-menu', (e, params) => {
    if (!params.isEditable) return;
    const items = [];
    if (params.editFlags.canCut) items.push({ label: '剪切', role: 'cut' });
    if (params.editFlags.canCopy) items.push({ label: '复制', role: 'copy' });
    if (params.editFlags.canPaste) items.push({ label: '粘贴', role: 'paste' });
    if (params.editFlags.canSelectAll) items.push({ label: '全选', role: 'selectAll' });
    if (items.length) Menu.buildFromTemplate(items).popup({ window: mainWin });
  });
  if (process.env.YIRI_DEBUG) {
    mainWin.webContents.on('console-message', (e, level, message, line, sourceId) => console.log('RENDERER[' + level + '] ' + message + ' @' + line));
    mainWin.webContents.on('did-fail-load', (e, code, desc) => console.log('DID_FAIL_LOAD ' + code + ' ' + desc));
    mainWin.webContents.on('render-process-gone', (e, details) => console.log('RENDER_GONE ' + JSON.stringify(details)));
  }
  mainWin.loadFile(path.join(__dirname, 'index.html'));
  mainWin.webContents.once('dom-ready', () => { if (process.env.YIRI_DEBUG) console.log('DOM_READY'); });
  mainWin.on('close', (e) => {
    if (app.isQuitting) return;
    let keep = true;
    try { keep = loadData().settings.keepAlive !== false; } catch (_) {}
    if (!keep) return;
    e.preventDefault();
    mainWin.hide();
    if (!trayBalloonShown && tray && typeof tray.displayBalloon === 'function') {
      trayBalloonShown = true;
      try { tray.displayBalloon({ title: '一日仍在后台运行', content: '后台运行中，右键托盘图标可退出' }); } catch (_) {}
    }
  });
  mainWin.on('closed', () => {
    mainWin = null;
    let keep = true;
    try { keep = loadData().settings.keepAlive !== false; } catch (_) {}
    if (!app.isQuitting && !keep) app.quit();
  });
}

function createFloatWindow() {
  if (floatWin && !floatWin.isDestroyed()) return floatWin;
  const disp = screen.getPrimaryDisplay();
  const wa = disp.workArea;
  const data = loadData();
  const width = Math.max(300, Math.min(560, Number(data.settings.floatWidth) || 380));
  const height = 220;
  floatWin = new BrowserWindow({
    width,
    height,
    x: wa.x + wa.width - width - 24,
    y: wa.y + 24,
    frame: false,
    transparent: true,
    resizable: false,
    alwaysOnTop: true,
    skipTaskbar: false,
    show: false,
    title: '一日悬浮窗',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false
    }
  });
  floatWin.setAlwaysOnTop(true, 'floating');
  floatWin.loadFile(path.join(__dirname, 'float.html'));
  floatWin.once('ready-to-show', () => {
    if (floatState.visible) floatWin.showInactive();
  });
  floatWin.on('closed', () => { floatWin = null; });
  return floatWin;
}

function setFloatVisible(on, persist = false) {
  floatState.visible = !!on;
  if (on) {
    createFloatWindow();
    if (floatWin) {
      const data = loadData();
      const width = Math.max(300, Math.min(560, Number(data.settings.floatWidth) || 380));
      floatWin.setSize(width, floatWin.getBounds().height || 220);
      floatWin.showInactive();
      floatWin.webContents.send('float:visible', true);
      floatWin.webContents.send('data:changed', data);
    }
  } else if (floatWin && !floatWin.isDestroyed()) {
    floatWin.hide();
  }
  if (persist) {
    const data = loadData();
    data.settings.floatEnabled = !!on;
    writeData(data);
    if (mainWin && !mainWin.isDestroyed()) mainWin.webContents.send('data:changed', data);
  }
  return floatState.visible;
}

function broadcastData(data, includeMain = true) {
  if (includeMain && mainWin && !mainWin.isDestroyed()) mainWin.webContents.send('data:changed', data);
  if (floatWin && !floatWin.isDestroyed() && floatWin.webContents) floatWin.webContents.send('data:changed', data);
}

function applyLoginItem(autoStart) {
  if (process.platform !== 'win32' && process.platform !== 'darwin') return;
  try {
    const args = app.isPackaged ? ['--hidden'] : [app.getAppPath(), '--hidden'];
    app.setLoginItemSettings({ openAtLogin: !!autoStart, path: process.execPath, args });
  } catch (e) { /* 系统不支持时忽略 */ }
}

function rebuildTrayMenu() {
  if (!tray) return;
  try {
    const data = loadData();
    const auto = data.settings.autoStart !== false;
    tray.setContextMenu(Menu.buildFromTemplate([
      { label: '打开一日', click: () => showMainWindow() },
      { label: '显示悬浮窗', click: () => setFloatVisible(true, true) },
      { label: '隐藏悬浮窗', click: () => setFloatVisible(false, true) },
      { type: 'separator' },
      { label: '开机自启动', type: 'checkbox', checked: auto, click: (item) => {
        const d = loadData();
        d.settings.autoStart = !!item.checked;
        const saved = writeData(d);
        applyLoginItem(saved.settings.autoStart);
        broadcastData(saved, true);
        rebuildTrayMenu();
      } },
      { type: 'separator' },
      { label: '退出', click: () => { app.isQuitting = true; app.quit(); } }
    ]));
  } catch (e) { /* 忽略 */ }
}

function setupTray() {
  try {
    const iconPath = path.join(__dirname, 'assets', 'icon.png');
    if (!fs.existsSync(iconPath)) return;
    const img = nativeImage.createFromPath(iconPath).resize({ width: 16, height: 16 });
    tray = new Tray(img);
    tray.setToolTip('一日 · 电脑版');
    rebuildTrayMenu();
    tray.on('double-click', () => showMainWindow());
  } catch (e) { /* 无托盘环境忽略 */ }
}

// ---------------- IPC ----------------


// ---------------- 日记（只存密文；密钥仅在主进程解锁后驻留内存） ----------------
function diaryEncPayload(title, content, images) {
  const o = { title: String(title || ''), content: String(content || '') };
  if (Array.isArray(images) && images.length) o.images = images.map(String);
  return JSON.stringify(o);
}
function diaryParsePlain(plain) {
  if (!plain) return null;
  try {
    const o = JSON.parse(plain);
    return {
      title: String(o.title || ''),
      content: String(o.content || ''),
      images: Array.isArray(o.images) ? o.images.map(String).filter(Boolean) : []
    };
  } catch (_) { return null; }
}
function diaryDecryptOne(d) {
  const plain = diaryCrypto.decryptString(diaryKey, d.enc);
  return diaryParsePlain(plain);
}
function diaryDecryptList(data) {
  const out = [];
  for (const d of data.diaries || []) {
    const p = diaryDecryptOne(d);
    out.push({
      uuid: d.uuid,
      title: p ? p.title : '',
      content: p ? p.content : '',
      images: p ? p.images : [],
      readable: !!p,
      createdMs: Number(d.createdMs) || 0,
      updatedMs: Number(d.updatedMs) || 0
    });
  }
  out.sort((a, b) => (b.createdMs - a.createdMs) || (b.updatedMs - a.updatedMs));
  return out;
}
function diaryTombstone(data, uuid, kind, ms) {
  if (!Array.isArray(data.tombstones)) data.tombstones = [];
  const cur = data.tombstones.find(t => t.uuid === uuid);
  if (cur) { if (ms > (cur.deletedMs || 0)) { cur.deletedMs = ms; cur.kind = kind; } return; }
  data.tombstones.push({ uuid, kind, deletedMs: ms });
}
function diaryRemoveMedia(data, uuid, now) {
  data.diaryMedia = (data.diaryMedia || []).filter(m => m.uuid !== uuid);
  try { const f = sync.diaryMediaPath(diaryMediaDir, uuid); if (fs.existsSync(f)) fs.unlinkSync(f); } catch (_) {}
  if (now) diaryTombstone(data, uuid, 'diary_media', now);
}
function diaryImportImage(data, srcPath, now) {
  const st = fs.statSync(srcPath);
  if (!st.isFile() || st.size <= 0) throw new Error('图片无效');
  if (st.size > 20 * 1024 * 1024) throw new Error('图片过大（单张不超过 20MB）');
  const bytes = fs.readFileSync(srcPath);
  const enc = diaryCrypto.encryptBytes(diaryKey, bytes);
  const uuid = genUuid();
  fs.mkdirSync(diaryMediaDir, { recursive: true });
  fs.writeFileSync(sync.diaryMediaPath(diaryMediaDir, uuid), enc);
  data.diaryMedia.push({ uuid, size: bytes.length, updatedMs: now });
  return uuid;
}
function diaryCommit(before, data) {
  const saved = writeData(data);
  if (syncEngine) syncEngine.onLocalDataChanged(saved, before);
  broadcastData(saved, true);
  return saved;
}
function diaryAuthStatus(data) {
  const a = data && data.diaryAuth;
  return { setUp: !!(a && a.salt && a.hash), unlocked: !!diaryKey };
}


// ---------------- 电脑版检查更新（GitHub Releases 的 desktop-v* 最新版） ----------------
function compareVer(a, b) {
  const x = String(a || '').replace(/^v/, '').split('.').map(n => Number(n) || 0);
  const y = String(b || '').replace(/^v/, '').split('.').map(n => Number(n) || 0);
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    const d = (x[i] || 0) - (y[i] || 0);
    if (d) return d;
  }
  return 0;
}
function httpsGetBuffer(url, redirects = 0) {
  return new Promise((resolve, reject) => {
    if (redirects > 5) return reject(new Error('重定向过多'));
    const req = https.get(url, { headers: { 'User-Agent': 'yiri-desktop/' + APP_VERSION, 'Accept': 'application/vnd.github+json, application/octet-stream' } }, (res) => {
      const sc = res.statusCode || 0;
      if (sc >= 300 && sc < 400 && res.headers.location) {
        res.resume();
        const next = new URL(res.headers.location, url).toString();
        return httpsGetBuffer(next, redirects + 1).then(resolve, reject);
      }
      if (sc !== 200) { res.resume(); return reject(new Error('HTTP ' + sc)); }
      const chunks = []; let size = 0;
      res.on('data', c => { size += c.length; if (size > 512 * 1024) { req.destroy(); return; } chunks.push(c); });
      res.on('end', () => resolve(Buffer.concat(chunks)));
      res.on('error', reject);
    });
    req.setTimeout(10000, () => req.destroy(new Error('请求超时')));
    req.on('error', reject);
  });
}
async function checkDesktopUpdate() {
  const text = (await httpsGetBuffer('https://api.github.com/repos/18122958207/yiri/releases?per_page=30')).toString('utf8');
  let arr;
  try { arr = JSON.parse(text); } catch (_) { return { ok: false, error: '返回格式错误' }; }
  if (!Array.isArray(arr)) return { ok: false, error: '没有可用版本' };
  for (const rel of arr) {
    const tag = String(rel.tag_name || '');
    if (!tag.startsWith('desktop-v')) continue;
    const assets = Array.isArray(rel.assets) ? rel.assets : [];
    const asset = assets.find(a => /\.zip$/i.test(String(a.name || '')));
    if (!asset) continue;
    const version = tag.slice('desktop-v'.length);
    return {
      ok: true, version, notes: String(rel.body || ''), url: String(asset.browser_download_url || ''),
      name: String(asset.name || ''), size: Number(asset.size) || 0,
      hasUpdate: compareVer(version, APP_VERSION) > 0
    };
  }
  return { ok: false, error: '没有找到电脑版安装包' };
}
function downloadDesktopUpdate(info, onProgress) {
  return new Promise((resolve, reject) => {
    const url = info && info.url; if (!url) return reject(new Error('缺少下载地址'));
    const dir = app.getPath('downloads') || dataDir;
    fs.mkdirSync(dir, { recursive: true });
    const fname = String((info && info.name) || ('yiri-desktop-v' + ((info && info.version) || '') + '-win64.zip')).replace(/[\\/:*?"<>|]/g, '_');
    const dest = path.join(dir, fname);
    try {
      const st = fs.statSync(dest);
      const expect = Number(info && info.size) || 0;
      if (st.isFile() && st.size > 0 && (!expect || st.size === expect)) return resolve(dest);
    } catch (_) {}
    const tmp = dest + '.part';
    const start = (u, redirects = 0) => {
      if (redirects > 5) return reject(new Error('重定向过多'));
      const req = https.get(u, { headers: { 'User-Agent': 'yiri-desktop/' + APP_VERSION, 'Accept': 'application/octet-stream' } }, (res) => {
        const sc = res.statusCode || 0;
        if (sc >= 300 && sc < 400 && res.headers.location) {
          res.resume();
          return start(new URL(res.headers.location, u).toString(), redirects + 1);
        }
        if (sc !== 200) { res.resume(); return reject(new Error('HTTP ' + sc)); }
        const total = Number(res.headers['content-length']) || Number(info.size) || 0;
        let received = 0, lastPct = -1;
        const out = fs.createWriteStream(tmp);
        res.on('data', c => {
          received += c.length;
          if (total > 0) {
            const pct = Math.min(100, Math.floor(received * 100 / total));
            if (pct !== lastPct) { lastPct = pct; try { onProgress({ percent: pct, received, total }); } catch (_) {} }
          }
        });
        res.pipe(out);
        out.on('finish', () => { out.close(() => { try { fs.renameSync(tmp, dest); } catch (e) { return reject(e); } resolve(dest); }); });
        out.on('error', (e) => { try { fs.unlinkSync(tmp); } catch (_) {} reject(e); });
      });
      req.setTimeout(120000, () => req.destroy(new Error('下载超时')));
      req.on('error', reject);
    };
    start(url);
  });
}

function setupIpc() {
  ipcMain.handle('app:info', () => ({
    version: APP_VERSION,
    electron: process.versions.electron,
    platform: process.platform,
    dataDir,
    attachDir
  }));

  ipcMain.handle('data:load', () => loadData());

  ipcMain.handle('data:save', (event, data) => {
    const skip = !!(data && data._skipTombstoneOnce);
    const before = loadData();
    const next = normalizeData(data);
    if (!skip) addDiffTombstones(before, next, nowMs());
    const saved = writeData(next);
    // 主界面发起的保存：只需同步给悬浮窗
    if (floatWin && !floatWin.isDestroyed() && floatWin.webContents) {
      floatWin.webContents.send('data:changed', saved);
    }
    if (syncEngine) syncEngine.onLocalDataChanged(saved, before);
    return saved;
  });

  ipcMain.handle('sync:status', () => (syncEngine ? syncEngine.snapshot() : null));
  ipcMain.handle('sync:now', () => (syncEngine ? syncEngine.syncNow() : false));

  ipcMain.handle('float:setEnabled', (event, on) => setFloatVisible(on, true));

  ipcMain.handle('app:keepAliveStatus', () => {
    const st = loadData().settings;
    return { keepAlive: st.keepAlive !== false, autoStart: st.autoStart !== false, tray: !!tray, platform: process.platform };
  });

  ipcMain.handle('app:setKeepAlive', (event, opts) => {
    const data = loadData();
    if (opts && typeof opts.keepAlive === 'boolean') data.settings.keepAlive = opts.keepAlive;
    if (opts && typeof opts.autoStart === 'boolean') data.settings.autoStart = opts.autoStart;
    const saved = writeData(data);
    applyLoginItem(saved.settings.autoStart !== false);
    rebuildTrayMenu();
    return { ok: true, keepAlive: saved.settings.keepAlive !== false, autoStart: saved.settings.autoStart !== false, tray: !!tray, platform: process.platform };
  });

  ipcMain.on('float:complete', (event, taskId) => {
    const before = loadData();
    const data = normalizeData(before);
    if (toggleCompleteInData(data, Number(taskId))) {
      const saved = writeData(data);
      broadcastData(saved, true);
      if (floatWin && !floatWin.isDestroyed()) floatWin.webContents.send('data:changed', saved);
      if (syncEngine) syncEngine.onLocalDataChanged(saved, before);
    }
  });

  ipcMain.on('float:openMain', () => { showMainWindow(); });

  ipcMain.on('float:hide', () => setFloatVisible(false, true));

  ipcMain.on('float:resize', (event, size) => {
    if (!floatWin || floatWin.isDestroyed()) return;
    const data = loadData();
    const width = Math.max(300, Math.min(560, Math.round(Number(size.width) || data.settings.floatWidth || 380)));
    const height = Math.max(96, Math.min(520, Math.round(Number(size.height) || 220)));
    floatWin.setContentSize(width, height);
  });


  ipcMain.handle('diary:status', () => diaryAuthStatus(loadData()));

  ipcMain.handle('diary:setupPassword', (event, pw) => {
    const password = String(pw || '');
    if (password.length < 4) return { ok: false, error: '密码至少 4 位' };
    const before = loadData();
    if (before.diaryAuth && before.diaryAuth.hash) return { ok: false, error: '已设置密码' };
    const data = JSON.parse(JSON.stringify(before));
    data.diaryAuth = diaryCrypto.makeCredential(password, 0, nowMs());
    diaryKey = diaryCrypto.deriveKey(password);
    diaryCommit(before, data);
    return { ok: true, entries: diaryDecryptList(data) };
  });

  ipcMain.handle('diary:unlock', (event, pw) => {
    const data = loadData();
    if (!data.diaryAuth || !data.diaryAuth.hash) return { ok: false, error: '未设置密码' };
    if (!diaryCrypto.verifyCredential(data.diaryAuth, String(pw || ''))) return { ok: false, error: '密码错误' };
    diaryKey = diaryCrypto.deriveKey(String(pw || ''));
    return { ok: true, entries: diaryDecryptList(data) };
  });

  ipcMain.handle('diary:lock', () => { diaryKey = null; return { ok: true }; });

  ipcMain.handle('diary:list', () => {
    if (!diaryKey) return { ok: false, locked: true, entries: [] };
    return { ok: true, entries: diaryDecryptList(loadData()) };
  });

  ipcMain.handle('diary:pickImages', async () => {
    const res = await dialog.showOpenDialog(mainWin, {
      title: '选择图片',
      properties: ['openFile', 'multiSelections'],
      filters: [{ name: '图片', extensions: ['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp'] }]
    });
    if (res.canceled) return [];
    return res.filePaths || [];
  });

  ipcMain.handle('diary:save', (event, payload) => {
    if (!diaryKey) return { ok: false, error: '日记已锁定' };
    const p = payload && typeof payload === 'object' ? payload : {};
    const title = String(p.title || '').trim();
    const content = String(p.content || '').trim();
    const newPaths = Array.isArray(p.newPaths) ? p.newPaths.filter(x => typeof x === 'string' && x) : [];
    const wantExisting = Array.isArray(p.images) ? p.images.map(String) : [];
    const before = loadData();
    const data = JSON.parse(JSON.stringify(before));
    const now = nowMs();
    const tag = (data.settings && data.settings.sync && data.settings.sync.deviceTag) || '';
    const uuid = String(p.uuid || '');
    let old = uuid ? data.diaries.find(d => d.uuid === uuid) : null;
    if (uuid && !old) return { ok: false, error: '日记不存在' };
    const oldPlain = old ? diaryDecryptOne(old) : null;
    const oldImages = oldPlain ? oldPlain.images : [];
    const kept = old ? wantExisting.filter(u => oldImages.includes(u)) : [];
    if (!title && !content && kept.length === 0 && newPaths.length === 0) return { ok: false, error: '写点什么吧' };
    const imported = [];
    try {
      for (const src of newPaths.slice(0, Math.max(0, 9 - kept.length))) {
        imported.push(diaryImportImage(data, src, now));
      }
    } catch (e) {
      for (const u of imported) diaryRemoveMedia(data, u, 0);
      return { ok: false, error: String((e && e.message) || e) };
    }
    const images = kept.concat(imported);
    const enc = diaryEncPayload(title, content, images);
    const encStr = diaryCrypto.encryptString(diaryKey, enc);
    if (!encStr) return { ok: false, error: '加密失败' };
    if (old) {
      old.enc = encStr;
      old.updatedMs = now;
      old.rev = (Number(old.rev) || 0) + 1;
      old.revDev = tag;
      for (const u of oldImages) if (!images.includes(u)) diaryRemoveMedia(data, u, now);
    } else {
      data.diaries.push({ uuid: genUuid(), enc: encStr, createdMs: now, updatedMs: now, rev: 1, revDev: tag });
      for (const u of images) {
        const m = data.diaryMedia.find(x => x.uuid === u);
        if (m) m.updatedMs = now;
      }
    }
    const saved = diaryCommit(before, data);
    return { ok: true, entries: diaryDecryptList(saved) };
  });

  ipcMain.handle('diary:delete', (event, uuid) => {
    if (!diaryKey) return { ok: false, error: '日记已锁定' };
    const before = loadData();
    const data = JSON.parse(JSON.stringify(before));
    const idx = (data.diaries || []).findIndex(d => d.uuid === uuid);
    if (idx < 0) return { ok: false, error: '日记不存在' };
    const old = data.diaries[idx];
    const plain = diaryDecryptOne(old);
    const images = plain ? plain.images : [];
    const now = nowMs();
    data.diaries.splice(idx, 1);
    diaryTombstone(data, uuid, 'diary', now);
    for (const u of images) diaryRemoveMedia(data, u, now);
    const saved = diaryCommit(before, data);
    return { ok: true, entries: diaryDecryptList(saved) };
  });

  ipcMain.handle('diary:changePassword', (event, payload) => {
    const oldPw = String((payload && payload.oldPw) || '');
    const newPw = String((payload && payload.newPw) || '');
    if (newPw.length < 4) return { ok: false, error: '新密码至少 4 位' };
    const before = loadData();
    if (!before.diaryAuth || !diaryCrypto.verifyCredential(before.diaryAuth, oldPw)) return { ok: false, error: '原密码错误' };
    const oldKey = diaryCrypto.deriveKey(oldPw);
    const newKey = diaryCrypto.deriveKey(newPw);
    const data = JSON.parse(JSON.stringify(before));
    const now = nowMs();
    const tag = (data.settings && data.settings.sync && data.settings.sync.deviceTag) || '';
    for (let i = 0; i < (data.diaries || []).length; i++) {
      const d = data.diaries[i];
      const plain = diaryCrypto.decryptString(oldKey, d.enc);
      if (plain == null) return { ok: false, error: '日记解密失败，未修改密码' };
      const enc = diaryCrypto.encryptString(newKey, plain);
      if (!enc) return { ok: false, error: '加密失败，未修改密码' };
      d.enc = enc;
      d.updatedMs = now + i;
      d.rev = (Number(d.rev) || 0) + 1;
      d.revDev = tag;
    }
    for (const m of data.diaryMedia || []) {
      const f = sync.diaryMediaPath(diaryMediaDir, m.uuid);
      if (!fs.existsSync(f)) continue;
      const bytes = fs.readFileSync(f);
      const plain = diaryCrypto.decryptBytes(oldKey, bytes);
      if (!plain) return { ok: false, error: '图片解密失败，未修改密码' };
      const enc = diaryCrypto.encryptBytes(newKey, plain);
      fs.writeFileSync(f, enc);
      m.updatedMs = now;
    }
    data.diaryAuth = diaryCrypto.makeCredential(newPw, Number(before.diaryAuth.ver) || 0, now);
    diaryKey = newKey;
    const saved = diaryCommit(before, data);
    return { ok: true, entries: diaryDecryptList(saved) };
  });

  ipcMain.handle('attachments:pick', async () => {
    const res = await dialog.showOpenDialog(mainWin, {
      title: '选择附件',
      properties: ['openFile', 'multiSelections']
    });
    if (res.canceled || !res.filePaths.length) return [];
    const out = [];
    for (const src of res.filePaths) {
      try {
        const base = path.basename(src);
        const safe = base.replace(/[\\/:*?"<>|]/g, '_');
        const dest = path.join(attachDir, Date.now() + '_' + safe);
        fs.copyFileSync(src, dest);
        const ext = path.extname(base).toLowerCase();
        const imgExt = ['.png', '.jpg', '.jpeg', '.gif', '.webp', '.bmp', '.svg'];
        out.push({
          id: 'a' + nowMs() + Math.random().toString(36).slice(2, 6),
          name: base,
          path: dest,
          size: fs.statSync(dest).size,
          kind: imgExt.includes(ext) ? 'image' : (ext === '.pdf' ? 'pdf' : 'file')
        });
      } catch (e) { /* 跳过失败文件 */ }
    }
    return out;
  });

  ipcMain.handle('attachments:readText', async (event, p) => {
    try {
      if (!p || !fs.existsSync(p)) return { ok: false, error: '文件不存在' };
      const st = fs.statSync(p);
      if (st.size > 2 * 1024 * 1024) return { ok: false, error: '文本太大（超过 2MB），请用系统程序打开' };
      return { ok: true, text: fs.readFileSync(p).toString('utf8') };
    } catch (e) {
      return { ok: false, error: String((e && e.message) || e) };
    }
  });

  ipcMain.handle('shell:openPath', async (event, p) => {
    if (!p || !fs.existsSync(p)) return '文件不存在';
    return await shell.openPath(p);
  });

  ipcMain.handle('shell:showItem', (event, p) => {
    if (p && fs.existsSync(p)) shell.showItemInFolder(p);
  });

  ipcMain.handle('data:openDir', async () => {
    return await shell.openPath(dataDir);
  });

  ipcMain.handle('data:export', async (event, data) => {
    const d = new Date();
    const name = `一日备份-${d.getFullYear()}${String(d.getMonth() + 1).padStart(2, '0')}${String(d.getDate()).padStart(2, '0')}.json`;
    const res = await dialog.showSaveDialog(mainWin, {
      title: '导出备份',
      defaultPath: name,
      filters: [{ name: '一日备份', extensions: ['json'] }]
    });
    if (res.canceled || !res.filePath) return { ok: false };
    try {
      fs.writeFileSync(res.filePath, JSON.stringify(normalizeData(data), null, 2), 'utf8');
      return { ok: true, path: res.filePath };
    } catch (e) {
      return { ok: false, error: String(e) };
    }
  });

  ipcMain.handle('data:import', async () => {
    const res = await dialog.showOpenDialog(mainWin, {
      title: '导入备份',
      properties: ['openFile'],
      filters: [{ name: '一日备份', extensions: ['json'] }]
    });
    if (res.canceled || !res.filePaths.length) return { ok: false };
    try {
      const raw = JSON.parse(fs.readFileSync(res.filePaths[0], 'utf8'));
      if (!raw || !Array.isArray(raw.tasks)) return { ok: false, error: '文件不是有效的一日备份' };
      return { ok: true, data: normalizeData(raw), path: res.filePaths[0] };
    } catch (e) {
      return { ok: false, error: '读取失败：' + e.message };
    }
  });
}


  ipcMain.handle('updater:check', async () => {
    try { return await checkDesktopUpdate(); } catch (e) { return { ok: false, error: String((e && e.message) || e) }; }
  });
  ipcMain.handle('updater:download', async (event, info) => {
    try {
      const dest = await downloadDesktopUpdate(info, (p) => { try { event.sender.send('updater:progress', p); } catch (_) {} });
      shell.showItemInFolder(dest);
      return { ok: true, path: dest };
    } catch (e) { return { ok: false, error: String((e && e.message) || e) }; }
  });
  ipcMain.handle('updater:reveal', (event, p) => {
    const target = String(p || '');
    if (!target || !fs.existsSync(target)) return { ok: false, error: '文件不存在' };
    shell.showItemInFolder(target);
    return { ok: true };
  });

// ---------------- 同步联调自动化（仅 YIRI_SYNC_SHOT_DIR 时启用） ----------------

function _testHttp(opts, body) {
  return new Promise((resolve, reject) => {
    const req = http.request(opts, (res) => {
      const chunks = [];
      res.on('data', c => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, body: Buffer.concat(chunks) }));
    });
    req.on('error', reject);
    req.setTimeout(6000, () => req.destroy(new Error('timeout')));
    if (body) req.write(body);
    req.end();
  });
}

async function runSyncAutomation(outDir) {
  fs.mkdirSync(outDir, { recursive: true });
  const wait = (ms) => new Promise(r => setTimeout(r, ms));
  const results = {};
  const log = (name, obj) => { results[name] = obj; console.log('SYNC_TEST ' + name + ' ' + JSON.stringify(obj)); };
  await wait(1200);
  try { await mainWin.webContents.executeJavaScript('window.yiri.syncNow()', true); } catch (e) {}
  // 等 UDP 发现 + 自动同步 / 手动同步完成并拉回附件
  for (let i = 0; i < 24; i++) {
    await wait(500);
    const d = loadData();
    const note = d.notes.find(n => n.uuid === 'phone-note-1');
    const attOk = !!(note && note.attachments && note.attachments[0] && note.attachments[0].path && fs.existsSync(note.attachments[0].path));
    if (d.tasks.some(t => t.uuid === 'phone-task-1') && attOk) break;
  }
  const d1 = loadData();
  const pTask = d1.tasks.find(t => t.uuid === 'phone-task-1');
  const cTask = d1.tasks.find(t => t.uuid === 'phone-child-1');
  const pFree = d1.tasks.find(t => t.uuid === 'phone-free-1');
  const pOd = d1.tasks.find(t => t.uuid === 'phone-task-1@od');
  const pNote = d1.notes.find(n => n.uuid === 'phone-note-1');
  const att = pNote && pNote.attachments && pNote.attachments[0];
  log('client', {
    phoneTask: !!pTask,
    childLinked: !!(pTask && cTask && cTask.parentId === pTask.id),
    phoneFree: !!(pFree && pFree.inTodo === 1 && pFree.forDay === 0 && pFree.startMs == null),
    overdueLinked: !!(pTask && pOd && pOd.srcId === pTask.id && pOd.flag === 1 && pOd.forDay === 0 && pOd.inTodo === 1),
    phoneNote: !!pNote,
    attExists: !!(att && att.path && fs.existsSync(att.path)),
    attBytes: att && att.path && fs.existsSync(att.path) ? fs.readFileSync(att.path).toString('utf8') : '',
    presetDeleted: !d1.tasks.some(t => t.uuid === 'to-delete-uuid'),
    desktopKept: d1.tasks.some(t => t.uuid === 'pc-task-1'),
    sessionSynced: d1.sessions.some(x => x.uuid === 'phone-session-1'),
    recordSynced: d1.records.some(x => x.uuid === 'phone-record-1'),
    syncEnabled: !!(d1.settings.sync && d1.settings.sync.enabled),
    peerCount: (syncEngine ? syncEngine.peers.size : 0)
  });
  // 反向测试：模拟安卓客户端把数据推到电脑端的 HTTP 服务
  const code = d1.settings.sync.pairCode;
  const now = Date.now();
  const pushPayload = {
    app: '一日', schema: 18,
    tasks: [
      { uuid: 'client-push-task', title: '客户端推给电脑的任务', is_body: 1, tree_root: 1, quad: 1, cycle: 0, cycle_n: 1, body_time: -1, dur_min: 0, prio: 1, done: false, done_at: null, marked: false, in_todo: 1, created_ms: now, updated_ms: now, rev: 1, rev_dev: 'android2' },
      { uuid: 'client-push-free', title: '客户端推的自由待办', is_body: 0, tree_root: 0, quad: 1, cycle: 0, cycle_n: 1, body_time: -1, dur_min: 0, start_ms: null, prio: 1, done: false, done_at: null, marked: false, in_todo: 1, for_day: 0, created_ms: now, updated_ms: now, rev: 1, rev_dev: 'android2' },
      { uuid: 'client-push-od', title: '客户端推的逾期派生', src_uuid: 'client-push-task', is_body: 0, tree_root: 0, quad: 1, cycle: 0, cycle_n: 1, body_time: -1, dur_min: 0, start_ms: null, prio: 2, done: false, done_at: null, marked: false, flag: 1, in_todo: 1, for_day: 0, created_ms: now, updated_ms: now, rev: 1, rev_dev: 'android2' }
    ],
    notes: [], note_files: [], sessions: [], records: [], tombstones: [], memos: [], app_usage: []
  };
  let postRes = { status: 0, body: Buffer.alloc(0) };
  try {
    postRes = await _testHttp({
      host: '127.0.0.1', port: sync.HTTP_PORT, path: '/sync', method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Yiri-Code': code, 'X-Yiri-Since': '0', 'Content-Length': Buffer.byteLength(JSON.stringify(pushPayload)) }
    }, Buffer.from(JSON.stringify(pushPayload), 'utf8'));
  } catch (e) { log('postErr', String(e)); }
  let resp = null;
  try { resp = JSON.parse(postRes.body.toString('utf8')); } catch (e) {}
  await wait(700);
  const d2 = loadData();
  let pushed = null;
  try { pushed = JSON.parse(fs.readFileSync('/tmp/yiri_mock_push.json', 'utf8')); } catch (e) {}
  const pushedTasks = (pushed && Array.isArray(pushed.tasks)) ? pushed.tasks : [];
  const pFreePush = pushedTasks.find(t => t.uuid === 'pc-free-1');
  const pOdPush = pushedTasks.find(t => t.uuid === 'pc-od-1');
  const cPush = d2.tasks.find(t => t.uuid === 'client-push-task');
  const cFree = d2.tasks.find(t => t.uuid === 'client-push-free');
  const cOd = d2.tasks.find(t => t.uuid === 'client-push-od');
  log('server', {
    status: postRes.status,
    mergedPush: !!cPush,
    mergedFree: !!(cFree && cFree.inTodo === 1 && cFree.forDay === 0),
    mergedOdLinked: !!(cPush && cOd && cOd.srcId === cPush.id),
    responseHasDesktop: !!(resp && Array.isArray(resp.tasks) && resp.tasks.some(t => t.uuid === 'pc-task-1')),
    responseHasPhoneTask: !!(resp && Array.isArray(resp.tasks) && resp.tasks.some(t => t.uuid === 'phone-task-1')),
    pushedFreeInTodo: pFreePush && pFreePush.in_todo,
    pushedFreeForDay: pFreePush && pFreePush.for_day,
    pushedOdSrcUuid: pOdPush && pOdPush.src_uuid,
    responseApp: resp && resp.app
  });
  // 服务端附件下载
  let fileRes = { status: 0, body: Buffer.alloc(0) };
  try {
    fileRes = await _testHttp({ host: '127.0.0.1', port: sync.HTTP_PORT, path: '/file?u=pc-att-1', method: 'GET', headers: { 'X-Yiri-Code': code } });
  } catch (e) {}
  let badRes = { status: 0 };
  try { badRes = await _testHttp({ host: '127.0.0.1', port: sync.HTTP_PORT, path: '/ping', method: 'GET', headers: { 'X-Yiri-Code': '0000' } }); } catch (e) {}
  let pingRes = { status: 0 };
  try { pingRes = await _testHttp({ host: '127.0.0.1', port: sync.HTTP_PORT, path: '/ping', method: 'GET', headers: { 'X-Yiri-Code': code } }); } catch (e) {}
  log('files', { fileStatus: fileRes.status, fileBody: fileRes.body.toString('utf8'), wrongCode: badRes.status, ping: pingRes.status });
  // 渲染层状态 + 设置页截图
  let rs = {};
  try {
    rs = await mainWin.webContents.executeJavaScript(`({ tasks: window.__yiriState().tasks.length, hasPhone: window.__yiriState().tasks.some(t => t.uuid === 'phone-task-1'), hasPush: window.__yiriState().tasks.some(t => t.uuid === 'client-push-task') })`, true);
  } catch (e) { rs = { error: String(e) }; }
  log('renderer', rs);
  try {
    await mainWin.webContents.executeJavaScript('window.__yiriGo("settings")', true);
    await wait(700);
    const img = await mainWin.webContents.capturePage();
    fs.writeFileSync(path.join(outDir, 'sync-settings.png'), img.toPNG());
  } catch (e) {}
  const c = results.client || {}, sv = results.server || {}, f = results.files || {};
  const pass = !!(c.phoneTask && c.childLinked && c.phoneFree && c.overdueLinked && c.phoneNote && c.attExists && c.attBytes === 'PHONEIMG' && c.presetDeleted && c.desktopKept && c.sessionSynced && c.recordSynced &&
    sv.status === 200 && sv.mergedPush && sv.mergedFree && sv.mergedOdLinked && sv.responseHasDesktop && sv.responseHasPhoneTask &&
    sv.pushedFreeInTodo === 1 && sv.pushedFreeForDay === 0 && sv.pushedOdSrcUuid === 'pc-task-1' &&
    f.fileStatus === 200 && f.fileBody === 'PCATT' && f.wrongCode === 403 && f.ping === 200 &&
    rs.hasPhone && rs.hasPush);
  results.SUMMARY = { pass };
  console.log('SYNC SUMMARY pass=' + pass);
  try { fs.writeFileSync(path.join(outDir, 'sync-results.json'), JSON.stringify(results, null, 2), 'utf8'); } catch (e) {}
  app.exit(pass ? 0 : 1);
}

// ---------------- 自动化验证 / 截图（仅 YIRI_SHOT_DIR 时启用） ----------------

async function runAutomation(outDir) {
  fs.mkdirSync(outDir, { recursive: true });
  const wait = (ms) => new Promise(r => setTimeout(r, ms));
  const exec = (js) => mainWin.webContents.executeJavaScript(js, true);
  const cap = async (name) => {
    await wait(450);
    const img = await mainWin.webContents.capturePage();
    fs.writeFileSync(path.join(outDir, name + '.png'), img.toPNG());
  };
  const results = {};
  const log = (name, obj) => {
    results[name] = obj;
    console.log('TEST ' + name + ' ' + JSON.stringify(obj));
  };
  await wait(900);
  await exec('window.__yiriDemo()');
  await wait(1100);
  await cap('1-待办页');

  // 待办项手机化外观 + 页头统计
  const todoUiRes = await exec(`(() => {
    const item = [...document.querySelectorAll('.todo-item[data-zone="today"]')].find(x => x.textContent.includes('整理错题本'));
    const free = document.querySelector('.todo-item[data-zone="free"]');
    const sub = (document.querySelector('.page-sub') || {}).textContent || '';
    const chips = item ? {
      bar: !!item.querySelector('.prio-bar'),
      timer: (item.querySelector('button[data-action="timer"]') || {}).textContent.trim(),
      check: !!item.querySelector('.check'),
      meta: (item.querySelector('.todo-meta') || {}).textContent || ''
    } : null;
    return {
      ok: !!(item && free && chips && chips.bar && chips.timer === '计' && chips.check && chips.meta.includes('高优先级') && chips.meta.includes('重点看概率论') && /完成\\s+\\d+\\/\\d+/.test(sub) && sub.includes('专注')),
      sub, chips, freeTitle: free ? (free.querySelector('.todo-title') || {}).textContent : ''
    };
  })()`);
  log('TODO_UI', todoUiRes);

  // 待办页跟随时间轴选中的日期（昨日→今日待办为空，自由区不变）
  const dayFollowRes = await exec(`(async () => {
    todoTlDay = dayStart(nowMs()) - DAY; todoTlScrolledKey = ''; renderPageOnly();
    await new Promise(r => setTimeout(r, 200));
    const sub = (document.querySelector('.page-sub') || {}).textContent || '';
    const title = (document.querySelector('.panel-title') || {}).textContent || '';
    const todayItems = document.querySelectorAll('#zoneToday .todo-item').length;
    const freeItems = document.querySelectorAll('#zoneFree .todo-item').length;
    todoTlDay = dayStart(nowMs()); todoTlScrolledKey = ''; renderPageOnly();
    await new Promise(r => setTimeout(r, 300));
    return { ok: sub.includes('昨天') && title.includes('昨天待办') && todayItems === 0 && freeItems === 2, sub, title, todayItems, freeItems };
  })()`);
  log('TODO_DAY_FOLLOW', dayFollowRes);

  // 待办：自由区拖到今日待办（模拟指针拖动）
  const dragRes = await exec(`(async () => {
    const item = document.querySelector('.todo-item[data-zone="free"]');
    const zone = document.getElementById('zoneToday');
    if (!item || !zone) return { ok:false, why:'missing item/zone' };
    const id = Number(item.dataset.todoId);
    const r = item.getBoundingClientRect(); const zr = zone.getBoundingClientRect();
    const opt = (x,y) => ({ bubbles:true, cancelable:true, clientX:x, clientY:y, button:0, pointerId:1, pointerType:'mouse', isPrimary:true });
    item.dispatchEvent(new PointerEvent('pointerdown', opt(r.left + 60, r.top + r.height/2)));
    window.dispatchEvent(new PointerEvent('pointermove', opt(r.left + 100, r.top + 20)));
    window.dispatchEvent(new PointerEvent('pointermove', opt(zr.left + 80, zr.top + 80)));
    window.dispatchEvent(new PointerEvent('pointerup', opt(zr.left + 80, zr.top + 80)));
    await new Promise(r => setTimeout(r, 400));
    const s = window.__yiriState();
    const t = s.tasks.find(x => x.id === id);
    return { ok: !!(t && t.inTodo === 1), inTodo: t && t.inTodo, forDay: t && t.forDay };
  })()`);
  log('TODODRAG', dragRes);
  await cap('2-待办页-自由区拖入今日待办');

  // 待办时间轴：日 / 三 / 周 / 月四视图 + 已安排·统计
  const tlDay = await exec(`(() => {
    const blocks = document.querySelectorAll('.todo-tl-scroll .tl-block').length;
    const nowLine = !!document.querySelector('.todo-tl-scroll .tl-now');
    const tabs = document.querySelectorAll('.todo-tl-bar .tl-tab').length;
    const sc = document.querySelector('.todo-tl-scroll');
    return { blocks, nowLine, tabs, scrollTop: sc ? sc.scrollTop : -1 };
  })()`);
  log('TODOTL_DAY', tlDay);
  const tl3 = await exec(`(async () => {
    document.querySelector('[data-action="todo-tl-view"][data-view="1"]').click();
    await new Promise(r => setTimeout(r, 350));
    return { cols: document.querySelectorAll('.wk-cols .wk-col').length, blocks: document.querySelectorAll('.wk-block').length };
  })()`);
  log('TODOTL_3', tl3);
  await cap('2b-待办页时间轴-三');
  const tlWeek = await exec(`(async () => {
    document.querySelector('[data-action="todo-tl-view"][data-view="2"]').click();
    await new Promise(r => setTimeout(r, 350));
    return { cols: document.querySelectorAll('.wk-cols .wk-col').length, blocks: document.querySelectorAll('.wk-block').length, scrollTop: (document.querySelector('.wk-scroll') || {}).scrollTop || 0 };
  })()`);
  log('TODOTL_WEEK', tlWeek);
  await cap('2c-待办页时间轴-周');
  const tlMonth = await exec(`(async () => {
    document.querySelector('[data-action="todo-tl-view"][data-view="3"]').click();
    await new Promise(r => setTimeout(r, 350));
    return { cells: document.querySelectorAll('.month-cell').length, bars: document.querySelectorAll('.month-bar').length, active: (document.querySelector('.tl-tab.active') || {}).textContent || '' };
  })()`);
  log('TODOTL_MONTH', tlMonth);
  await cap('2d-待办页时间轴-月');
  const tlPlan = await exec(`(async () => {
    document.querySelector('[data-action="todo-plan-stats"]').click();
    await new Promise(r => setTimeout(r, 350));
    const modal = document.querySelector('.modal');
    const hasPlan = !!(modal && modal.textContent.includes('已安排'));
    const grouped = document.querySelectorAll('#planStatsBody .plan-list-row').length;
    const toggle = document.getElementById('planGroupToggle');
    if (toggle) toggle.click();
    await new Promise(r => setTimeout(r, 250));
    const byTime = document.querySelectorAll('#planStatsBody .plan-list-row').length;
    return { hasPlan, grouped, byTime };
  })()`);
  log('TODOTL_PLAN', tlPlan);
  await cap('2e-待办页-已安排统计');
  await exec(`(() => { closeModal(); document.querySelector('[data-action="todo-tl-view"][data-view="0"]').click(); })()`);
  await wait(300);
  const tlBack = await exec(`({ blocks: document.querySelectorAll('.todo-tl-scroll .tl-block').length })`);
  log('TODOTL_BACK', tlBack);

  // 待办：今日待办拖回自由区
  const dragBackRes = await exec(`(async () => {
    const items = [...document.querySelectorAll('.todo-item[data-zone="today"]')];
    const item = items.find(x => x.textContent.includes('回邮件给导师'));
    const zone = document.getElementById('zoneFree');
    if (!item || !zone) return { ok:false, why:'missing item/zone' };
    const id = Number(item.dataset.todoId);
    const r = item.getBoundingClientRect(), zr = zone.getBoundingClientRect();
    const opt = (x,y) => ({ bubbles:true, cancelable:true, clientX:x, clientY:y, button:0, pointerId:11, pointerType:'mouse', isPrimary:true });
    item.dispatchEvent(new PointerEvent('pointerdown', opt(r.left + 80, r.top + r.height/2)));
    window.dispatchEvent(new PointerEvent('pointermove', opt(r.left + 120, r.top + 10)));
    window.dispatchEvent(new PointerEvent('pointermove', opt(zr.left + 100, zr.top + 90)));
    window.dispatchEvent(new PointerEvent('pointerup', opt(zr.left + 100, zr.top + 90)));
    await new Promise(r => setTimeout(r, 500));
    const s = window.__yiriState();
    const t = s.tasks.find(x => x.id === id);
    const inFreeZone = !!document.querySelector('.todo-item[data-todo-id="' + id + '"][data-zone="free"]');
    return { ok: !!(t && t.inTodo === 1 && t.forDay === 0 && inFreeZone), inTodo: t && t.inTodo, forDay: t && t.forDay, inFreeZone };
  })()`);
  log('TODO_DRAG_BACK', dragBackRes);

  // 待办手机式操作：快速添加（回车连续录入、行首 - 子任务）
  const quickRes = await exec(`(async () => {
    document.querySelector('[data-action="todo-quick-menu"]').click();
    await new Promise(r => setTimeout(r, 200));
    const pop = document.querySelector('.popup');
    const btn = pop ? [...pop.querySelectorAll('button')].find(b => b.textContent.includes('快速添加')) : null;
    if (!btn) return { ok:false, why:'no quick menu item' };
    btn.click();
    await new Promise(r => setTimeout(r, 250));
    const inp = document.getElementById('qaInput');
    inp.value = '快速添加一';
    inp.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    await new Promise(r => setTimeout(r, 350));
    inp.value = '- 快速添加子';
    inp.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    await new Promise(r => setTimeout(r, 350));
    const tip = (document.getElementById('qaTip') || {}).textContent || '';
    const rows = document.querySelectorAll('#qaList .qa-row').length;
    document.getElementById('qaDone').click();
    await new Promise(r => setTimeout(r, 400));
    const s = window.__yiriState();
    const p = s.tasks.find(t => t.title === '快速添加一');
    const c = s.tasks.find(t => t.title === '快速添加子');
    const today = dayStart(Date.now());
    return { ok: !!(p && c && p.forDay === today && p.inTodo === 1 && c.parentId === p.id && c.forDay === today && tip.includes('已添加 2 条') && rows === 2 && !document.getElementById('qaInput')), tip, rows, parentId: c && c.parentId, pId: p && p.id, childDom: !!document.querySelector('.todo-item[data-todo-id="' + (c && c.id) + '"]') };
  })()`);
  log('TODO_QUICK', quickRes);

  // 批量粘贴多行 + 多选批量打标签 / 完成 / 删除
  const batchRes = await exec(`(async () => {
    document.querySelector('[data-action="todo-quick-menu"]').click();
    await new Promise(r => setTimeout(r, 180));
    const pop = document.querySelector('.popup');
    const btn = pop ? [...pop.querySelectorAll('button')].find(b => b.textContent.includes('批量粘贴')) : null;
    if (!btn) return { ok:false, why:'no batch menu item' };
    btn.click();
    await new Promise(r => setTimeout(r, 220));
    document.getElementById('bpText').value = '批量甲\\n- 批量乙\\n批量丙';
    document.getElementById('bpSave').click();
    await new Promise(r => setTimeout(r, 450));
    let s = window.__yiriState();
    const a = s.tasks.find(t => t.title === '批量甲');
    const b = s.tasks.find(t => t.title === '批量乙');
    const c = s.tasks.find(t => t.title === '批量丙');
    if (!a || !b || !c) return { ok:false, why:'batch items missing', a:!!a, b:!!b, c:!!c };
    const parentOk = b.parentId === a.id && a.forDay === dayStart(Date.now());
    const ids = [a.id, b.id, c.id];
    document.querySelector('[data-action="todo-batch-toggle"]').click();
    await new Promise(r => setTimeout(r, 220));
    for (const id of ids) { document.querySelector('.todo-item[data-todo-id="' + id + '"]').click(); await new Promise(r => setTimeout(r, 180)); }
    const selBar = (document.querySelector('.todo-sel-bar') || {}).textContent || '';
    document.querySelector('[data-action="todo-sel-tag"]').click();
    await new Promise(r => setTimeout(r, 220));
    document.getElementById('btTag').value = '批量标签';
    document.getElementById('btSave').click();
    await new Promise(r => setTimeout(r, 420));
    s = window.__yiriState();
    const tagged = ids.every(id => { const x = s.tasks.find(t => t.id === id); return x && x.tag === '批量标签'; });
    // 多选两条 → 批量完成
    document.querySelector('[data-action="todo-batch-toggle"]').click();
    await new Promise(r => setTimeout(r, 200));
    for (const id of [a.id, c.id]) { document.querySelector('.todo-item[data-todo-id="' + id + '"]').click(); await new Promise(r => setTimeout(r, 180)); }
    document.querySelector('[data-action="todo-sel-done"]').click();
    await new Promise(r => setTimeout(r, 250));
    const ok1 = document.getElementById('confirmOk'); if (ok1) ok1.click();
    await new Promise(r => setTimeout(r, 500));
    s = window.__yiriState();
    const doneOk = !!(s.tasks.find(t => t.id === a.id).done && s.tasks.find(t => t.id === c.id).done && !s.tasks.find(t => t.id === b.id).done && s.records.filter(r => r.kind === 'done' && [a.id, c.id].includes(r.taskId)).length === 2);
    // 多选剩下一条 → 批量删除
    document.querySelector('[data-action="todo-batch-toggle"]').click();
    await new Promise(r => setTimeout(r, 200));
    document.querySelector('.todo-item[data-todo-id="' + b.id + '"]').click();
    await new Promise(r => setTimeout(r, 180));
    document.querySelector('[data-action="todo-sel-del"]').click();
    await new Promise(r => setTimeout(r, 250));
    const ok2 = document.getElementById('confirmOk'); if (ok2) ok2.click();
    await new Promise(r => setTimeout(r, 450));
    s = window.__yiriState();
    const delOk = !s.tasks.find(t => t.id === b.id) && !todoSelMode;
    // 清理测试数据
    const q1 = s.tasks.find(t => t.title === '快速添加一');
    const q2 = s.tasks.find(t => t.title === '快速添加子');
    const cleanup = new Set([a.id, b.id, c.id, q1 && q1.id, q2 && q2.id].filter(Boolean));
    S.tasks = S.tasks.filter(t => !cleanup.has(t.id));
    S.records = S.records.filter(r => !cleanup.has(r.taskId));
    await persist(); render();
    return { ok: parentOk && tagged && selBar.includes('已选 3 项') && doneOk && delOk, parentOk, tagged, selBar: selBar.replace(/\\s+/g, ' ').trim().slice(0, 40), doneOk, delOk };
  })()`);
  log('TODO_BATCH', batchRes);

  // 逾期待办：计划时段过完未完成 → 自由区红色待办；重新排时间轴 → 原任务标记已重排
  const overdueRes = await exec(`(async () => {
    const now = Date.now(), today = dayStart(now);
    const mkSrc = (title, extra = {}) => Object.assign({
      id: uid(), title, note: null, prio: 1, startMs: now - 2 * 3600000, durMin: 30,
      done: false, doneAt: null, marked: false, createdMs: now - 3 * 3600000, flag: 0, srcId: 0,
      resched: 0, backdated: 0, parentId: 0, inTodo: 1, treeRoot: 0, isBody: 0, originId: 0,
      quad: 3, cycle: 0, cycleDays: null, cycleN: 1, bodyTime: -1, forDay: today, lastDoneMs: 0,
      tag: '测试', memoId: 0, ord: 0, cycInto: 0
    }, extra);
    const normal = mkSrc('非紧急逾期测试', { prio: 1, quad: 3 });
    const urgentQuad = mkSrc('紧急象限逾期测试', { prio: 1, quad: 4 });
    const src = mkSrc('逾期测试任务', { prio: 2, quad: 3 });
    S.tasks.push(normal, urgentQuad, src);
    // 开关关闭时：即使是紧急任务也不生成
    S.settings.overdueAuto = false; await persist();
    const nOff = await ensureOverdue();
    const anyCopyOff = S.tasks.some(t => [normal.id, urgentQuad.id, src.id].includes(t.srcId));
    // 开关开启时：仅紧急任务生成（高优先级 + 紧急象限；普通任务不生成）
    S.settings.overdueAuto = true; await persist();
    const n = await ensureOverdue();
    await new Promise(r => setTimeout(r, 300));
    const copyNormal = S.tasks.find(t => t.srcId === normal.id);
    const copyUrgent = S.tasks.find(t => t.srcId === urgentQuad.id);
    const copy = window.__yiriState().tasks.find(t => t.srcId === src.id);
    const ruleOk = nOff === 0 && !anyCopyOff && n === 2 && !copyNormal && !!copyUrgent && !!copy;
    const copyDom = copy ? document.querySelector('.todo-item.overdue[data-todo-id="' + copy.id + '"]') : null;
    const overdueVisual = !!(copyDom && copyDom.querySelector('.todo-warn'));
    const copySnap = copy ? { flag: copy.flag, forDay: copy.forDay, inTodo: copy.inTodo, uuid: copy.uuid, srcId: copy.srcId } : null;
    let editOk = false;
    if (copy) {
      openTodoEditor(copy, {});
      await new Promise(r => setTimeout(r, 260));
      document.getElementById('tdDate').value = fmtDateInput(dayStart(now) + DAY);
      document.getElementById('tdTime').value = '09:00';
      document.getElementById('tdSave').click();
      await new Promise(r => setTimeout(r, 500));
      const s2 = window.__yiriState();
      const c2 = s2.tasks.find(t => t.id === copy.id);
      const sr2 = s2.tasks.find(t => t.id === src.id);
      editOk = !!(c2 && c2.startMs != null && c2.flag === 0 && c2.backdated === 0 && sr2 && sr2.resched === 1);
    }
    const clean = new Set([normal.id, urgentQuad.id, src.id, copy && copy.id, copyUrgent && copyUrgent.id].filter(Boolean));
    S.tasks = S.tasks.filter(t => !clean.has(t.id));
    S.records = S.records.filter(r => !clean.has(r.taskId));
    await persist(); render();
    return { ok: ruleOk && n >= 1 && !!(copySnap && copySnap.flag === 1 && copySnap.forDay === 0 && copySnap.inTodo === 1 && copySnap.srcId === src.id && String(copySnap.uuid || '').endsWith('@od')) && overdueVisual && editOk, ruleOk, nOff, n, normalCopy: !!copyNormal, urgentQuadCopy: !!copyUrgent, flag: copySnap && copySnap.flag, forDay: copySnap && copySnap.forDay, uuidOd: copySnap && String(copySnap.uuid || '').endsWith('@od'), overdueVisual, editOk };
  })()`);
  log('OVERDUE', overdueRes);

  // 计时：开始 → 暂停 → 继续 → 停止，写入专注记录
  const timerRes = await exec(`(async () => {
    const item = [...document.querySelectorAll('.todo-item[data-zone="today"]')].find(x => x.textContent.includes('整理错题本'));
    if (!item) return { ok:false, why:'no item' };
    const id = Number(item.dataset.todoId);
    item.querySelector('button[data-action="timer"]').click();
    await new Promise(r => setTimeout(r, 1300));
    const pill = document.getElementById('timerPill');
    const started = { on: pill.style.display !== 'none', title: document.getElementById('tpTitle').textContent, time: document.getElementById('tpTime').textContent, running: window.__yiriState().timer.running };
    pill.querySelector('button[data-action="timer-pause"]').click();
    await new Promise(r => setTimeout(r, 250));
    const paused = { running: window.__yiriState().timer.running, time: document.getElementById('tpTime').textContent };
    pill.querySelector('button[data-action="timer-pause"]').click();
    await new Promise(r => setTimeout(r, 350));
    pill.querySelector('button[data-action="timer-stop"]').click();
    await new Promise(r => setTimeout(r, 500));
    const s = window.__yiriState();
    const sess = s.sessions.filter(x => x.taskId === id);
    return { ok: started.on && started.running && !paused.running && s.timer === null && sess.length >= 1 && sess[sess.length-1].durMs >= 1000, started, paused, timerNow: s.timer, sessions: sess.length, dur: sess.length ? sess[sess.length-1].durMs : 0 };
  })()`);
  log('TIMER', timerRes);

  // 完成任务 → 衍生待办完成时本体被标记
  const completeRes = await exec(`(async () => {
    const s = window.__yiriState();
    const b = s.tasks.find(t => t.isBody === 1 && t.cycle === 1);
    const inst = s.tasks.find(t => t.isBody !== 1 && t.originId === b.id && !t.done);
    if (!inst) return { ok:false, why:'no cycle instance' };
    const before = { bodyMarked: !!b.marked, bodyDone: !!b.done, instDone: !!inst.done };
    document.querySelector('.todo-item[data-todo-id="' + inst.id + '"] .check').click();
    await new Promise(r => setTimeout(r, 300));
    const okBtn = document.getElementById('confirmOk'); if (okBtn) okBtn.click();
    await new Promise(r => setTimeout(r, 500));
    const s2 = window.__yiriState();
    const b2 = s2.tasks.find(x => x.id === b.id);
    const i2 = s2.tasks.find(x => x.id === inst.id);
    const recs = s2.records.filter(r => r.kind === 'done' && r.taskId === b.id);
    return { ok: !!(b2.marked && !b2.done && i2.done), before, bodyMarked: b2.marked, bodyDone: b2.done, instDone: i2.done, bodyDoneRecs: recs.length };
  })()`);
  log('DERIVED', completeRes);

  // 任务页
  await exec(`window.__yiriGo('task')`);
  await wait(1600);
  await cap('3-任务页');

  // 多级任务默认全部收起；新建任务自动聚焦并选中标题
  const taskDefaultRes = await exec(`(async () => {
    const s = window.__yiriState();
    const high = s.tasks.find(x => x.isBody === 1 && x.title.startsWith('高数'));
    const b1 = s.tasks.find(x => x.isBody === 1 && x.title.startsWith('考研数学'));
    const rootCount = s.tasks.filter(x => x.isBody === 1 && x.flag === 0 && !x.parentId).length;
    const shownRoots = document.querySelectorAll('.task-row').length;
    const highHidden = !document.querySelector('.task-row[data-task-id="' + high.id + '"]');
    document.querySelector('.task-row[data-task-id="' + b1.id + '"] .task-arrow').click();
    await new Promise(r => setTimeout(r, 300));
    const highShown = !!document.querySelector('.task-row[data-task-id="' + high.id + '"]');
    const c3 = s.tasks.find(x => x.isBody === 1 && x.title.startsWith('二次型'));
    const grandHidden = !document.querySelector('.task-row[data-task-id="' + c3.id + '"]');
    document.querySelector('[data-action="add-task"]').click();
    await new Promise(r => setTimeout(r, 300));
    const activeId = document.activeElement ? document.activeElement.id : '';
    closeModal();
    return { ok: highHidden && highShown && grandHidden && shownRoots === rootCount && activeId === 'teTitle', highHidden, highShown, grandHidden, shownRoots, rootCount, activeId };
  })()`);
  log('TASKDEFAULT', taskDefaultRes);
  await cap('3b-任务页-展开考研数学');

  // 右滑叶子任务 = 标记（带提示），不写 done、不写完成记录
  const swipeRes = await exec(`(async () => {
    const s = window.__yiriState();
    const t = s.tasks.find(x => x.isBody === 1 && x.title.startsWith('高数'));
    const row = document.querySelector('.task-row[data-task-id="' + t.id + '"]');
    const r = row.getBoundingClientRect();
    const opt = (x,y) => ({ bubbles:true, cancelable:true, clientX:x, clientY:y, button:0, pointerId:2, pointerType:'mouse', isPrimary:true });
    const x0 = r.left + r.width/3, y0 = r.top + r.height/2;
    row.dispatchEvent(new PointerEvent('pointerdown', opt(x0, y0)));
    window.dispatchEvent(new PointerEvent('pointermove', opt(x0 + 45, y0)));
    window.dispatchEvent(new PointerEvent('pointermove', opt(x0 + 110, y0)));
    await new Promise(r => setTimeout(r, 150));
    const hint = document.getElementById('swipeHint').textContent;
    return { hint, shown: document.getElementById('swipeHint').style.display, id: t.id, x: x0, y: y0 };
  })()`);
  await cap('4-任务页-右滑标记提示');
  const swipeDone = await exec(`(async () => {
    const s = window.__yiriState();
    const t = s.tasks.find(x => x.isBody === 1 && x.title.startsWith('高数'));
    const row = document.querySelector('.task-row[data-task-id="' + t.id + '"]');
    const r = row.getBoundingClientRect();
    const opt = (x,y) => ({ bubbles:true, cancelable:true, clientX:x, clientY:y, button:0, pointerId:2, pointerType:'mouse', isPrimary:true });
    window.dispatchEvent(new PointerEvent('pointermove', opt(r.left + 200, r.top + r.height/2)));
    window.dispatchEvent(new PointerEvent('pointerup', opt(r.left + 200, r.top + r.height/2)));
    await new Promise(r => setTimeout(r, 500));
    const s2 = window.__yiriState();
    const t2 = s2.tasks.find(x => x.id === t.id);
    const recs = s2.records.filter(r => r.kind === 'done' && r.taskId === t.id);
    return { marked: t2.marked, done: t2.done, doneRecs: recs.length, hintWas: document.getElementById('swipeHint').textContent };
  })()`);
  log('SWIPEMARK', { mid: swipeRes.hint, ...swipeDone });
  await cap('5-任务页-右滑标记后');

  // 父任务一键标记整棵子树
  const cascadeRes = await exec(`(async () => {
    const s = window.__yiriState();
    const parent = s.tasks.find(t => t.isBody === 1 && t.title.startsWith('考研数学'));
    await toggleBodyMarked(parent);
    await new Promise(r => setTimeout(r, 300));
    const s2 = window.__yiriState();
    const sub = s2.tasks.filter(t => t.isBody === 1 && ['考研数学','高数','线代','二次型'].some(k => t.title.startsWith(k)));
    const recs = s2.records.filter(r => r.kind === 'done' && r.taskId === parent.id);
    return { allMarked: sub.every(t => t.marked && !t.done), count: sub.length, progress: taskProgress(s2.tasks.find(t => t.id === parent.id)), doneRecs: recs.length };
  })()`);
  log('CASCADE', cascadeRes);
  await cap('6-任务页-父任务标记全部子任务');

  // 已完成子任务超过 2 个折叠成一行，可展开 / 收起（与手机端一致）
  const doneGroupRes = await exec(`(async () => {
    const s = window.__yiriState();
    const parent = s.tasks.find(t => t.isBody === 1 && t.title.startsWith('考研数学'));
    const added = [];
    for (let i = 1; i <= 3; i++) {
      const id = uid();
      added.push(id);
      s.tasks.push({ id, title: '已完成子任务 ' + i, note: null, prio: 1, startMs: null, durMin: 0, done: true, doneAt: Date.now() - i * 60000, marked: false, createdMs: Date.now(), flag: 0, srcId: 0, resched: 0, backdated: 0, parentId: parent.id, inTodo: 0, treeRoot: 0, isBody: 1, originId: 0, quad: 1, cycle: 0, cycleDays: null, cycleN: 1, bodyTime: -1, forDay: 0, lastDoneMs: 0, tag: null, memoId: 0, ord: 100 + i * 10, cycInto: 0 });
    }
    await persist(); render();
    await new Promise(r => setTimeout(r, 350));
    const group = [...document.querySelectorAll('.task-done-group')].find(x => x.dataset.id === String(parent.id));
    const foldedText = group ? group.textContent : '';
    const hiddenWhenFold = added.every(id => !document.querySelector('.task-row[data-task-id="' + id + '"]'));
    if (group) group.click();
    await new Promise(r => setTimeout(r, 300));
    const openGroup = [...document.querySelectorAll('.task-done-group')].find(x => x.dataset.id === String(parent.id));
    const openText = openGroup ? openGroup.textContent : '';
    const shownWhenOpen = added.every(id => !!document.querySelector('.task-row[data-task-id="' + id + '"]'));
    if (openGroup) openGroup.click();
    await new Promise(r => setTimeout(r, 300));
    const foldedAgain = !!document.querySelector('.task-done-group') && added.every(id => !document.querySelector('.task-row[data-task-id="' + id + '"]'));
    return { foldedOk: foldedText.includes('已完成 3 项') && hiddenWhenFold, openOk: openText.includes('收起这 3 项') && shownWhenOpen, foldedAgain, added };
  })()`);
  log('DONEGROUP', { foldedOk: doneGroupRes.foldedOk, openOk: doneGroupRes.openOk, foldedAgain: doneGroupRes.foldedAgain });
  await cap('6b-任务页-已完成子任务折叠');
  const doneGroupCleanRes = await exec(`(async () => {
    const s = window.__yiriState();
    const removed = s.tasks.filter(x => (x.title || '').startsWith('已完成子任务 '));
    const ids = new Set(removed.map(x => x.id));
    s.tasks = s.tasks.filter(x => !ids.has(x.id));
    await persist(); render();
    await new Promise(r => setTimeout(r, 300));
    return { foldedBack: !!document.querySelector('.task-done-group') };
  })()`);
  log('DONEGROUPCLEAN', doneGroupCleanRes);

  // 点击周期任务 → 手机端同款信息框（周期规则 / 下一次 / 每次出现在）
  const infoRes = await exec(`(async () => {
    const s = window.__yiriState();
    const t = s.tasks.find(x => x.isBody === 1 && x.title.startsWith('英语 · 二轮'));
    const row = document.querySelector('.task-row[data-task-id="' + t.id + '"]');
    row.click();
    await new Promise(r => setTimeout(r, 300));
    const sheet = document.querySelector('.ts-sheet');
    const txt = sheet ? sheet.textContent.replace(/\s+/g, ' ') : '';
    const labels = sheet ? [...sheet.querySelectorAll('.ts-btn')].map(b => b.textContent.trim()) : [];
    const ok = !!(sheet && txt.includes('周期：每天') && txt.includes('下一次：') && txt.includes('每次出现在：今日待办') && txt.includes('上次完成：') &&
      labels.includes('修改任务') && labels.includes('加子任务') && labels.includes('安排到今天') && labels.includes('放到时间轴') && labels.some(x => x === '完成' || x === '取消完成') && labels.includes('统计') && labels.includes('删除') && !labels.includes('标记'));
    return { ok, labels, txt: txt.slice(0, 180) };
  })()`);
  log('TASKINFO', infoRes);
  await cap('7b-任务页-周期任务信息框');
  await exec(`closeModal()`);
  await wait(200);

  // 信息框里完成本体任务
  const menuRes = await exec(`(async () => {
    const s = window.__yiriState();
    const t = s.tasks.find(x => x.isBody === 1 && x.title.startsWith('信号与系统'));
    const row = document.querySelector('.task-row[data-task-id="' + t.id + '"]');
    row.click();
    await new Promise(r => setTimeout(r, 300));
    const sheet = document.querySelector('.ts-sheet');
    const labels = sheet ? [...sheet.querySelectorAll('.ts-btn')].map(b => b.textContent.trim()) : [];
    const doneBtn = document.getElementById('tsDone');
    if (doneBtn) doneBtn.click();
    await new Promise(r => setTimeout(r, 300));
    const hasConfirm = !!document.getElementById('confirmOk');
    const okBtn = document.getElementById('confirmOk'); if (okBtn) okBtn.click();
    await new Promise(r => setTimeout(r, 500));
    const s2 = window.__yiriState();
    const t2 = s2.tasks.find(x => x.id === t.id);
    return { labels, hasConfirm, done: t2.done, marked: t2.marked, noMarkItem: labels.every(x => x !== '标记' && x !== '取消标记') };
  })()`);
  log('MENUDONE', menuRes);
  await cap('7-任务页-菜单完成本体');

  // 长按拖动：把「错题 · 概率论假设检验」拖成「英语 · 二轮真题精读」的子任务（带箭头 hint）
  const dragTaskRes = await exec(`(async () => {
    const s = window.__yiriState();
    const src = s.tasks.find(t => t.isBody === 1 && t.title.startsWith('错题'));
    const dst = s.tasks.find(t => t.isBody === 1 && t.title.startsWith('英语 · 二轮'));
    const sr = document.querySelector('.task-row[data-task-id="' + src.id + '"]');
    const dr = document.querySelector('.task-row[data-task-id="' + dst.id + '"]');
    const a = sr.getBoundingClientRect(), b = dr.getBoundingClientRect();
    const opt = (x,y) => ({ bubbles:true, cancelable:true, clientX:x, clientY:y, button:0, pointerId:3, pointerType:'mouse', isPrimary:true });
    sr.dispatchEvent(new PointerEvent('pointerdown', opt(a.left + a.width/2, a.top + a.height/2)));
    await new Promise(r => setTimeout(r, 420));
    window.dispatchEvent(new PointerEvent('pointermove', opt(b.left + b.width/2, b.top + b.height/2)));
    await new Promise(r => setTimeout(r, 150));
    const hint = document.getElementById('dragHint').textContent;
    const ghost = document.getElementById('dragGhost');
    const ghostText = ghost ? ghost.textContent : '';
    window.dispatchEvent(new PointerEvent('pointerup', opt(b.left + b.width/2, b.top + b.height/2)));
    await new Promise(r => setTimeout(r, 500));
    const s2 = window.__yiriState();
    const src2 = s2.tasks.find(x => x.id === src.id);
    const dst2 = s2.tasks.find(x => x.id === dst.id);
    const drow = document.querySelector('.task-row[data-task-id="' + dst.id + '"]');
    return { parentId: src2.parentId, expected: dst.id, hint, ghostText, srcMarked: src2.marked, dstMarked: dst2.marked, prog: taskProgress(dst2), fillW: drow ? drow.querySelector('.fill').style.width : null, bg: drow ? getComputedStyle(drow).backgroundColor : null, cls: drow ? drow.className : null };
  })()`);
  log('DRAGTASK', dragTaskRes);
  await cap('8-任务页-拖成子任务');

  // 笔记页 + 搜索 + 新建
  await exec(`window.__yiriGo('notes')`);
  await wait(450);
  await cap('9-笔记页');
  const noteRes = await exec(`(async () => {
    openNoteEditor(null);
    await new Promise(r => setTimeout(r, 250));
    document.getElementById('neTitle').value = '电脑版测试笔记';
    document.getElementById('neTitle').dispatchEvent(new Event('input'));
    document.getElementById('neBody').value = '这是电脑版新建笔记的正文。'; 
    document.getElementById('neBody').dispatchEvent(new Event('input'));
    document.getElementById('neSave').click();
    await new Promise(r => setTimeout(r, 600));
    const s = window.__yiriState();
    const n = s.notes.find(x => x.title === '电脑版测试笔记');
    noteQuery = '电脑版测试';
    render();
    await new Promise(r => setTimeout(r, 200));
    const cards = document.querySelectorAll('.note-card').length;
    const marked = document.querySelectorAll('.note-card mark').length;
    noteQuery = '';
    render();
    return { created: !!n, filtered: cards, marks: marked };
  })()`);
  log('NOTE', noteRes);

  // 附件图片：yiri-att:// 本地协议能否加载显示
  const attFile = path.join(outDir, '_att_test.png');
  fs.writeFileSync(attFile, Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAYAAADED76LAAAAFElEQVR4nGP8z8Dwn4EIwESMolGFlCkEAB8PAgH8z1pAAAAAAElFTkSuQmCC', 'base64'));
  const attRes = await exec(`(async () => {
    const n = { id: uid(), title: '附件测试', body: '检查图片显示', attachments: [{ id: 'att1', name: '测试图片.png', path: ${JSON.stringify(attFile)}, size: 0, kind: 'image' }], createdMs: Date.now(), updatedMs: Date.now() };
    S.notes.push(n); await persist(); page = 'notes'; render();
    await new Promise(r => setTimeout(r, 700));
    const img = document.querySelector('.att-thumb');
    const cardOk = document.querySelectorAll('.note-card').length;
    openImagePreview(n.attachments[0]);
    await new Promise(r => setTimeout(r, 500));
    const pimg = document.querySelector('#modalRoot img');
    const previewOk = !!(pimg && pimg.naturalWidth > 0);
    let zoomOk = false;
    if (pimg) {
      pimg.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
      await new Promise(r => setTimeout(r, 150));
      zoomOk = pimg.classList.contains('zoomed');
      pimg.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
      await new Promise(r => setTimeout(r, 100));
      zoomOk = zoomOk && !pimg.classList.contains('zoomed');
    }
    closeModal();
    return { cardOk, loaded: !!(img && img.naturalWidth > 0), previewOk, zoomOk, src: img ? img.getAttribute('src').slice(0, 20) : '' };
  })()`);
  log('ATTACH', attRes);
  await cap('9b-笔记页-附件图片');

  // 笔记附件：PDF 内置阅读器 / 文本查看器（从列表直接打开）
  const pdfFile = path.join(outDir, '_doc_test.pdf');
  fs.writeFileSync(pdfFile, Buffer.from('JVBERi0xLjMKJZOMi54gUmVwb3J0TGFiIEdlbmVyYXRlZCBQREYgZG9jdW1lbnQgKG9wZW5zb3VyY2UpCjEgMCBvYmoKPDwKL0YxIDIgMCBSCj4+CmVuZG9iagoyIDAgb2JqCjw8Ci9CYXNlRm9udCAvSGVsdmV0aWNhIC9FbmNvZGluZyAvV2luQW5zaUVuY29kaW5nIC9OYW1lIC9GMSAvU3VidHlwZSAvVHlwZTEgL1R5cGUgL0ZvbnQKPj4KZW5kb2JqCjMgMCBvYmoKPDwKL0NvbnRlbnRzIDcgMCBSIC9NZWRpYUJveCBbIDAgMCAzMDAgMTgwIF0gL1BhcmVudCA2IDAgUiAvUmVzb3VyY2VzIDw8Ci9Gb250IDEgMCBSIC9Qcm9jU2V0IFsgL1BERiAvVGV4dCAvSW1hZ2VCIC9JbWFnZUMgL0ltYWdlSSBdCj4+IC9Sb3RhdGUgMCAvVHJhbnMgPDwKCj4+IAogIC9UeXBlIC9QYWdlCj4+CmVuZG9iago0IDAgb2JqCjw8Ci9QYWdlTW9kZSAvVXNlTm9uZSAvUGFnZXMgNiAwIFIgL1R5cGUgL0NhdGFsb2cKPj4KZW5kb2JqCjUgMCBvYmoKPDwKL0F1dGhvciAoYW5vbnltb3VzKSAvQ3JlYXRpb25EYXRlIChEOjIwMjYxMjI0MjA1NDA1KzA4JzAwJykgL0NyZWF0b3IgKGFub255bW91cykgL0tleXdvcmRzICgpIC9Nb2REYXRlIChEOjIwMjYxMjI0MjA1NDA1KzA4JzAwJykgL1Byb2R1Y2VyIChSZXBvcnRMYWIgUERGIExpYnJhcnkgLSBcKG9wZW5zb3VyY2VcKSkgCiAgL1N1YmplY3QgKHVuc3BlY2lmaWVkKSAvVGl0bGUgKHVudGl0bGVkKSAvVHJhcHBlZCAvRmFsc2UKPj4KZW5kb2JqCjYgMCBvYmoKPDwKL0NvdW50IDEgL0tpZHMgWyAzIDAgUiBdIC9UeXBlIC9QYWdlcwo+PgplbmRvYmoKNyAwIG9iago8PAovRmlsdGVyIFsgL0FTQ0lJODVEZWNvZGUgL0ZsYXRlRGVjb2RlIF0gL0xlbmd0aCAxNTYKPj4Kc3RyZWFtCkdhcFFoMEU9RiwwVVxIM1RccE5ZVF5RS2s/dGM+SVAsO1cjVTFeMjNpaFBFTV8/Q1QzIUszSDM9V2tXbFRnZmxlITQ8W21LXUZVcjZ0UVg3LkttOGsuMEw/XVE9WnFaLnRqXTZRWTdrJUExPDFGQEh0Lk9CUT5USWJVTHJhYlFEVmBrdDNPKjhCc2IjYzo2NlxeXWFfXit0QU5+PmVuZHN0cmVhbQplbmRvYmoKeHJlZgowIDgKMDAwMDAwMDAwMCA2NTUzNSBmIAowMDAwMDAwMDYxIDAwMDAwIG4gCjAwMDAwMDAwOTIgMDAwMDAgbiAKMDAwMDAwMDE5OSAwMDAwMCBuIAowMDAwMDAwMzkyIDAwMDAwIG4gCjAwMDAwMDA0NjAgMDAwMDAgbiAKMDAwMDAwMDcyMSAwMDAwMCBuIAowMDAwMDAwNzgwIDAwMDAwIG4gCnRyYWlsZXIKPDwKL0lEIApbPDMyNGZhNjk5ZTlhNzJlNDU5YTU3NDhjOTU3NmQwOGE2PjwzMjRmYTY5OWU5YTcyZTQ1OWE1NzQ4Yzk1NzZkMDhhNj5dCiUgUmVwb3J0TGFiIGdlbmVyYXRlZCBQREYgZG9jdW1lbnQgLS0gZGlnZXN0IChvcGVuc291cmNlKQoKL0luZm8gNSAwIFIKL1Jvb3QgNCAwIFIKL1NpemUgOAo+PgpzdGFydHhyZWYKMTAyNgolJUVPRgo=', 'base64'));
  const txtFile = path.join(outDir, '_doc_test.txt');
  fs.writeFileSync(txtFile, '一日文本附件预览测试\n第二行：内置查看器读取本地文本', 'utf8');
  const docNoteRes = await exec(`(async () => {
    const n = { id: uid(), title: 'PDF与文本附件', body: '测试内置阅读器', attachments: [
      { id: 'attpdf', name: '测试文档.pdf', path: ${JSON.stringify(pdfFile)}, size: 1397, kind: 'pdf' },
      { id: 'atttxt', name: '说明.txt', path: ${JSON.stringify(txtFile)}, size: 80, kind: 'file' }
    ], createdMs: Date.now(), updatedMs: Date.now() };
    S.notes.push(n); await persist(); page = 'notes'; render();
    await new Promise(r => setTimeout(r, 450));
    let nth = document.querySelector('.note-card[data-id="' + n.id + '"]');
    let chip = nth ? [...nth.querySelectorAll('.file-chip')].find(x => x.textContent.includes('测试文档')) : null;
    if (!chip) return { ok:false, why:'no pdf chip' };
    chip.click();
    await new Promise(r => setTimeout(r, 800));
    const frame = document.getElementById('pdfPreviewFrame');
    const pdfOk = !!(frame && frame.src.startsWith('yiri-att://') && document.querySelector('.modal.xwide'));
    closeModal();
    await new Promise(r => setTimeout(r, 150));
    nth = document.querySelector('.note-card[data-id="' + n.id + '"]');
    chip = nth ? [...nth.querySelectorAll('.file-chip')].find(x => x.textContent.includes('说明.txt')) : null;
    if (!chip) return { ok:false, why:'no txt chip', pdfOk };
    chip.click();
    await new Promise(r => setTimeout(r, 700));
    const txt = (document.getElementById('textPreviewBody') || {}).textContent || '';
    const strOk = txt.includes('一日文本附件预览测试');
    closeModal();
    return { ok: pdfOk && strOk, pdfOk, strOk, txt: txt.slice(0, 36) };
  })()`);
  log('NOTEDOC', docNoteRes);
  await cap('9c-笔记页-PDF与文本附件');

// 一日回看页（对齐手机端：计划 / 专注·完成 / 使用三栏、周视图、环形统计、补录计时）
  await exec(`window.__yiriGo('day')`);
  await wait(600);
  await cap('10-一日页-回看');
  const reviewRes = await exec(`(async () => {
    const wait = (ms) => new Promise(r => setTimeout(r, ms));
    const cols = [...document.querySelectorAll('.rv-col-head span')].map(x => x.textContent);
    const planBlocks = document.querySelectorAll('.rv-plan').length;
    const tracks = document.querySelectorAll('.rv-track, .rv-marker').length;
    const usageEls = [...document.querySelectorAll('.rv-usage')];
    const usageLabels = usageEls.map(x => (x.querySelector('.t') || {}).textContent || '');
    const usageOk = usageEls.length >= 3 && usageLabels.includes('抖音·小江的一加') && usageLabels.includes('哔哩哔哩·小江的一加') && usageLabels.includes('抖音·小江的平板') && !document.querySelector('.rv-usage-empty');
    // 点应用使用色块看详情（标题 app·设备）
    let usageDetailOk = false;
    if (usageEls[0]) {
      usageEls[0].click(); await wait(220);
      const sm = document.querySelector('.modal');
      const st = sm ? sm.textContent : '';
      usageDetailOk = !!(sm && (sm.querySelector('h2') || {}).textContent.includes('·') && st.includes('应用：') && st.includes('设备：') && st.includes('时长：'));
      closeModal(); await wait(200);
    }
    const hasOldEdit = !!document.querySelector('[data-action="day-edit"]');
    const hasEditInReview = !!document.querySelector('.todo-tl-scroll .tl-block.editing');
    // 统计切换：完成任务 + 按优先级
    const metricBtns = [...document.querySelectorAll('[data-action="review-metric"]')];
    const catBtns = [...document.querySelectorAll('[data-action="review-cat"]')];
    const doneBtn = metricBtns.find(b => b.textContent.includes('完成'));
    if (doneBtn) doneBtn.click();
    await wait(220);
    const catPriBtn = [...document.querySelectorAll('[data-action="review-cat"]')].find(b => b.textContent.includes('优先级'));
    if (catPriBtn) catPriBtn.click();
    await wait(220);
    const statTitle = (document.querySelector('.rv-stat-head b') || {}).textContent || '';
    const rows = [...document.querySelectorAll('.rv-stat-row .n')].map(x => x.textContent);
    const donutBg = getComputedStyle(document.querySelector('.rv-donut')).backgroundImage;
    // 补录计时弹窗 + 保存
    const sBefore = window.__yiriState().sessions.length;
    document.querySelector('[data-action="review-backfill"]').click();
    await wait(280);
    const modalTitle = (document.querySelector('.modal h2') || {}).textContent || '';
    const bfItems = document.querySelectorAll('.bf-item').length;
    const bfDefault = (document.getElementById('bfTitle') || {}).value || '';
    const titleInput = document.getElementById('bfTitle');
    const startInput = document.getElementById('bfStart');
    const durInput = document.getElementById('bfDur');
    if (titleInput && startInput && durInput) {
      titleInput.value = '补录专注测试';
      titleInput.dispatchEvent(new Event('input', { bubbles: true }));
      startInput.value = '08:00';
      durInput.value = '20';
      document.getElementById('bfSave').click();
      await wait(650);
    }
    const sAfter = window.__yiriState().sessions;
    const savedSession = sAfter.length === sBefore + 1 && sAfter.some(x => x.title === '补录专注测试' && Number(x.durMs) === 20 * 60000);
    // 点专注记录 → 同名统计（月历热力图 + 记录清单）
    const stEl = [...document.querySelectorAll('.rv-track.clickable')].find(x => x.textContent.includes('补录专注测试'));
    let sessionMenuOk = false, statsOk = false;
    if (stEl) {
      stEl.click(); await wait(240);
      const sheet = document.querySelector('.ts-sheet');
      const ss = document.getElementById('ssStats');
      sessionMenuOk = !!(sheet && ss && document.getElementById('ssAgain') && document.getElementById('ssDelete') && sheet.textContent.includes('同名统计'));
      if (ss) {
        ss.click(); await wait(380);
        const stRoot = document.getElementById('statsRoot');
        const listTxt = document.querySelector('.st-list-card') ? document.querySelector('.st-list-card').textContent : '';
        statsOk = !!(document.querySelector('.st-month-card') && document.querySelectorAll('.st-day:not(.empty)').length >= 28 && listTxt.includes('专注 20 分钟') && stRoot && stRoot.textContent.includes('累计专注'));
        closeModal(); await wait(260);
      }
    }
    // 周视图
    const weekBtn = document.querySelector('[data-action="review-view"][data-view="1"]');
    if (weekBtn) weekBtn.click();
    await wait(380);
    const weekCols = document.querySelectorAll('.rv-week-col').length;
    const weekHint = (document.querySelector('.review-bar-hint') || {}).textContent || '';
    const weekBackfill = !!document.querySelector('[data-action="review-backfill"]');
    const weekStat = (document.querySelector('.rv-stat-head b') || {}).textContent || '';
    const weekTracks = document.querySelectorAll('.rv-wtrack, .rv-wdot').length;
    const weekUsage = document.querySelectorAll('.rv-wusage').length;
    return {
      ok: cols.join('|') === '|计划|专注 · 完成|使用' && planBlocks > 0 && tracks > 0 && usageOk && usageDetailOk && !hasOldEdit && !hasEditInReview &&
        statTitle === '今日统计' && rows.some(x => x.includes('优先级')) && donutBg.includes('gradient') &&
        modalTitle.includes('补录') && bfItems > 0 && bfDefault.length > 0 && savedSession && sessionMenuOk && statsOk &&
        weekCols === 7 && weekHint.includes('每列左') && weekTracks > 0 && weekUsage > 0 && !weekBackfill && weekStat === '本周统计',
      cols, planBlocks, tracks, usageOk, usageLabels, usageDetailOk, hasOldEdit, hasEditInReview, statTitle, rows, donutBg: donutBg.slice(0, 48),
      modalTitle, bfItems, bfDefault, savedSession, sessionMenuOk, statsOk, weekCols, weekHint, weekTracks, weekUsage, weekBackfill, weekStat
    };
  })()`);
  log('REVIEW', reviewRes);
  await cap('10b-一日页-周视图');
  await exec(`document.querySelector('[data-action="review-view"][data-view="0"]').click()`);
  await wait(350);
  await exec(`(() => { const bs = document.querySelectorAll('[data-action="review-metric"]'); if (bs[1]) bs[1].click(); })()`);
  await wait(220);
  await cap('10c-一日页-统计切换');
  await exec(`openTaskStats('补录专注测试')`);
  await wait(450);
  await cap('10d-一日页-同名统计');
  await exec(`closeModal()`);
  await wait(250);

  // 待办时间轴编辑模式（对齐手机端：编辑在待办页日视图，拖动改时间、拉边缘改时长、双击空白排程）
  await exec(`window.__yiriGo('todo')`);
  await wait(450);
  const todoEditRes = await exec(`(async () => {
    const dayTab = document.querySelector('[data-action="todo-tl-view"][data-view="0"]');
    if (dayTab) { dayTab.click(); await new Promise(r => setTimeout(r, 260)); }
    const beforeEditing = document.querySelectorAll('.todo-tl-scroll .tl-block.editing').length;
    const editBtn = document.querySelector('[data-action="todo-edit"]');
    if (!editBtn) return { ok: false, why: 'no todo edit button' };
    editBtn.click();
    await new Promise(r => setTimeout(r, 350));
    const editScroll = document.querySelector('.todo-tl-scroll').scrollTop;
    const day = todoTlDayNow();
    const handles = document.querySelectorAll('.todo-tl-scroll .tl-block.editing .tl-handle').length;
    const list = todoTlTasks(day).filter(x => !x.done);
    const t = list.find(x => x.title.includes('深大 802')) || list[0];
    if (!t) return { ok: false, why: 'no scheduled task', handles };
    const before = { startMs: t.startMs, durMin: t.durMin };
    const opt = (x, y, id) => ({ bubbles: true, cancelable: true, clientX: x, clientY: y, button: 0, pointerId: id, pointerType: 'mouse', isPrimary: true });
    let block = document.querySelector('.todo-tl-scroll .tl-block[data-id="' + t.id + '"]');
    if (!block) return { ok: false, why: 'no block', handles, before };
    block.scrollIntoView({ block: 'center' });
    await new Promise(r => setTimeout(r, 130));
    let r = block.getBoundingClientRect();
    block.dispatchEvent(new PointerEvent('pointerdown', opt(r.left + r.width / 2, r.top + r.height / 2, 21)));
    window.dispatchEvent(new PointerEvent('pointermove', opt(r.left + r.width / 2, r.top + r.height / 2 + 28, 21)));
    await new Promise(x => setTimeout(x, 90));
    window.dispatchEvent(new PointerEvent('pointerup', opt(r.left + r.width / 2, r.top + r.height / 2 + 28, 21)));
    await new Promise(x => setTimeout(x, 620));
    const t1 = window.__yiriState().tasks.find(x => x.id === t.id);
    const afterMove = { startMs: t1.startMs, durMin: t1.durMin };
    block = document.querySelector('.todo-tl-scroll .tl-block[data-id="' + t.id + '"]');
    block.scrollIntoView({ block: 'center' });
    await new Promise(r => setTimeout(r, 130));
    const h = block.querySelector('.tl-handle.bottom');
    if (!h) return { ok: false, why: 'no bottom handle', handles, before, afterMove };
    const hr = h.getBoundingClientRect();
    h.dispatchEvent(new PointerEvent('pointerdown', opt(hr.left + hr.width / 2, hr.top + 5, 22)));
    window.dispatchEvent(new PointerEvent('pointermove', opt(hr.left + hr.width / 2, hr.top + 5 + 15, 22)));
    await new Promise(x => setTimeout(x, 90));
    window.dispatchEvent(new PointerEvent('pointerup', opt(hr.left + hr.width / 2, hr.top + 5 + 15, 22)));
    await new Promise(x => setTimeout(x, 620));
    const t2 = window.__yiriState().tasks.find(x => x.id === t.id);
    const afterResize = { startMs: t2.startMs, durMin: t2.durMin };
    const tl = document.querySelector('.todo-tl-scroll .tl');
    tl.scrollIntoView({ block: 'center' });
    await new Promise(r => setTimeout(r, 130));
    const tr = tl.getBoundingClientRect();
    tl.dispatchEvent(new MouseEvent('dblclick', { bubbles: true, cancelable: true, clientX: tr.left + 240, clientY: tr.top + 5 * 56 + 4 }));
    await new Promise(x => setTimeout(x, 330));
    const modal = document.querySelector('.modal');
    const modalTitle = ((modal && modal.querySelector('h2')) || {}).textContent || '';
    const timeVal = (document.getElementById('tdTime') || {}).value || '';
    const expected = fmtTime(day + 5 * 3600000);
    closeModal();
    document.querySelector('[data-action="todo-edit"]').click();
    await new Promise(x => setTimeout(x, 360));
    const stillEditing = document.querySelectorAll('.todo-tl-scroll .tl-block.editing').length;
    const movedMin = Math.round((afterMove.startMs - before.startMs) / 60000);
    return {
      ok: beforeEditing === 0 && editScroll > 0 && handles >= 4 && movedMin === 30 && afterMove.durMin === before.durMin &&
        afterResize.startMs === afterMove.startMs && Math.round(afterResize.durMin - afterMove.durMin) === 15 &&
        modalTitle.includes('排到时间轴') && timeVal === expected && stillEditing === 0,
      beforeEditing, editScroll, handles, before, afterMove, afterResize, movedMin, modalTitle, timeVal, expected, stillEditing
    };
  })()`);
  log('DAYEDIT', todoEditRes);
  await exec(`(() => { const b = document.querySelector('[data-action="todo-tl-now"]'); if (b) b.click(); })()`);
  await wait(450);
  await exec(`document.querySelector('[data-action="todo-edit"]').click()`);
  await wait(380);
  await cap('1b-待办页-编辑模式');
  await exec(`document.querySelector('[data-action="todo-edit"]').click()`);
  await wait(280);

  // 悬浮窗：同时两个任务都在
  const floatRes = await exec(`(async () => {
    await window.yiri.setFloatEnabled(true);
    return true;
  })()`);
  await wait(1200);
  let floatText = '';
  if (floatWin && !floatWin.isDestroyed()) {
    floatText = await floatWin.webContents.executeJavaScript('document.body.innerText', true);
    const img = await floatWin.webContents.capturePage();
    fs.writeFileSync(path.join(outDir, '11-悬浮窗-同时多个任务.png'), img.toPNG());
  }
  log('FLOAT', { opened: !!floatWin, text: floatText.replace(/\n+/g, ' | ') });

  // 悬浮窗点 ✓ 完成一个正在进行的衍生待办 → 主界面数据同步
  let floatCompleteRes = {};
  if (floatWin && !floatWin.isDestroyed()) {
    const before = loadData().tasks.filter(t => t.isBody !== 1 && !t.done && t.startMs != null).map(t => t.id);
    const targetId = await floatWin.webContents.executeJavaScript(`(async () => {
      const b = document.querySelector('.ok[data-complete]');
      if (!b) return null;
      const id = Number(b.getAttribute('data-complete'));
      b.click();
      return id;
    })()`, true);
    await wait(700);
    const d = loadData();
    const t = targetId ? d.tasks.find(x => x.id === targetId) : null;
    const body = t && t.originId ? d.tasks.find(x => x.id === t.originId) : null;
    const recs = targetId ? d.records.filter(r => r.kind === 'done' && r.taskId === targetId) : [];
    const ui = await exec(`window.__yiriState().tasks.find(x => x.id === ${Number(targetId) || 0})`);
    floatCompleteRes = { clicked: targetId, done: t && t.done, bodyMarked: body && body.marked, recs: recs.length, uiDone: ui && ui.done, beforePending: before.length };
    floatText = floatText.replace(/英语阅读[^|]*|数学一[^|]*/g, '');
  }
  log('FLOAT_COMPLETE', floatCompleteRes);

  // 设置页
  await exec(`window.__yiriGo('settings')`);
  await wait(500);
  await cap('12-设置页');
  await exec(`document.getElementById('keepAlive').closest('.card').scrollIntoView({ block: 'center' })`);
  await wait(350);
  await cap('12b-设置页-自启动与保活');
  await exec(`(() => { const m = document.querySelector('main'); if (m) m.scrollTop = 0; })()`);

  // 设置联动：起始时间 / 悬浮窗宽度 / 透明度
  const setRes = await exec(`(async () => {
    const sel = document.querySelector('[data-setting="dayStartHour"]');
    sel.value = '8'; sel.dispatchEvent(new Event('change', { bubbles: true }));
    await new Promise(r => setTimeout(r, 600));
    const afterHour = window.__yiriState().settings.dayStartHour;
    sel.value = '6'; sel.dispatchEvent(new Event('change', { bubbles: true }));
    await new Promise(r => setTimeout(r, 500));
    const fw = document.getElementById('floatWidth');
    fw.value = '440'; fw.dispatchEvent(new Event('input')); fw.dispatchEvent(new Event('change'));
    await new Promise(r => setTimeout(r, 900));
    const fo = document.getElementById('floatOpacity');
    fo.value = '0.6'; fo.dispatchEvent(new Event('input')); fo.dispatchEvent(new Event('change'));
    await new Promise(r => setTimeout(r, 700));
    const od = document.getElementById('overdueAuto');
    const hadToggle = !!od; const odBefore = od ? od.checked : false;
    let offSaved = null, onSaved = null;
    if (od) {
      od.checked = false; od.dispatchEvent(new Event('change', { bubbles: true }));
      await new Promise(r => setTimeout(r, 500));
      offSaved = window.__yiriState().settings.overdueAuto;
      od.checked = true; od.dispatchEvent(new Event('change', { bubbles: true }));
      await new Promise(r => setTimeout(r, 600));
      onSaved = window.__yiriState().settings.overdueAuto;
    }
    const toggleOk = hadToggle && odBefore === true && offSaved === false && onSaved === true;
    // 自启动与保活开关：默认开 → 关闭保存到主进程状态 → 恢复开
    const ka = document.getElementById('keepAlive');
    const as = document.getElementById('autoStart');
    const hadKeep = !!ka && !!as;
    const keepBefore = ka ? ka.checked : null, autoBefore = as ? as.checked : null;
    let keepOff = null, autoOff = null, keepOn = null, autoOn = null;
    if (ka && as) {
      ka.checked = false; ka.dispatchEvent(new Event('change', { bubbles: true })); await new Promise(r => setTimeout(r, 550));
      keepOff = await window.yiri.keepAliveStatus();
      ka.checked = true; ka.dispatchEvent(new Event('change', { bubbles: true })); await new Promise(r => setTimeout(r, 500));
      keepOn = await window.yiri.keepAliveStatus();
      as.checked = false; as.dispatchEvent(new Event('change', { bubbles: true })); await new Promise(r => setTimeout(r, 550));
      autoOff = await window.yiri.keepAliveStatus();
      as.checked = true; as.dispatchEvent(new Event('change', { bubbles: true })); await new Promise(r => setTimeout(r, 500));
      autoOn = await window.yiri.keepAliveStatus();
    }
    const keepToggleOk = hadKeep && keepBefore === true && autoBefore === true &&
      keepOff.keepAlive === false && keepOn.keepAlive === true && autoOff.autoStart === false && autoOn.autoStart === true &&
      keepOff.tray === true;
    return { afterHour, width: window.__yiriState().settings.floatWidth, opacity: window.__yiriState().settings.floatOpacity, toggleOk, offSaved, onSaved,
      keepToggleOk, keepOff, keepOn, autoOff, autoOn };
  })()`);
  await wait(400);
  const dset = loadData();
  let floatStyle = null;
  if (floatWin && !floatWin.isDestroyed()) {
    const b = floatWin.getBounds();
    const op = await floatWin.webContents.executeJavaScript("getComputedStyle(document.getElementById('card')).opacity", true);
    floatStyle = { width: b.width, height: b.height, opacity: op };
  }
  log('SETTINGS', { setRes, saved: { width: dset.settings.floatWidth, opacity: dset.settings.floatOpacity, hour: dset.settings.dayStartHour, overdueAuto: dset.settings.overdueAuto, keepAlive: dset.settings.keepAlive, autoStart: dset.settings.autoStart }, floatStyle });

  // 后台保活：关闭主窗口（默认保活开）应隐藏到托盘而不是退出，再次打开能恢复
  let keepRes = { hiddenOk: false, shownAgain: false };
  try {
    mainWin.close();
    await wait(450);
    const hidden = !!mainWin && !mainWin.isDestroyed() && !mainWin.isVisible();
    showMainWindow();
    await wait(600);
    const shown = !!mainWin && !mainWin.isDestroyed() && mainWin.isVisible();
    keepRes = { hiddenOk: hidden, shownAgain: shown };
  } catch (e) { keepRes = { hiddenOk: false, shownAgain: false, error: String(e) }; }
  log('KEEPALIVE', keepRes);

  // 版本不兼容提示截图（模拟收到「需先更新」状态）
  try {
    await exec(`window.__yiriGo('settings')`);
    await wait(900);
    await exec(`(() => {
      syncStatusCache = Object.assign({}, syncStatusCache || {}, {
        enabled: true, running: true, appVersion: '1.6.0', syncVersion: 1,
        statusText: '版本不兼容 · 需先更新后再同步',
        message: '版本不兼容：双方的一日 App 版本不一致，不能同步以免数据混乱。请先把两台设备都更新到最新版后再同步。',
        warning: '版本不兼容：双方的一日 App 版本不一致，不能同步以免数据混乱。请先把两台设备都更新到最新版后再同步。',
        detailText: '本机地址：192.168.1.100:47831 · 本机版本：v1.6.0 · 同步协议 v1 · 配对码：2468 · 已发现：192.168.1.101'
      });
      render();
    })()`);
    await wait(700);
    await exec(`(() => {
      syncStatusCache = Object.assign({}, syncStatusCache || {}, {
        enabled: true, running: true, appVersion: '1.6.0', syncVersion: 1,
        statusText: '版本不兼容 · 需先更新后再同步',
        message: '版本不兼容：双方的一日 App 版本不一致，不能同步以免数据混乱。请先把两台设备都更新到最新版后再同步。',
        warning: '版本不兼容：双方的一日 App 版本不一致，不能同步以免数据混乱。请先把两台设备都更新到最新版后再同步。',
        detailText: '本机地址：192.168.1.100:47831 · 本机版本：v1.6.0 · 同步协议 v1 · 配对码：2468 · 已发现：192.168.1.101'
      });
      updateSyncStatusDom();
      const sw = document.getElementById('syncWarningText');
      if (sw) sw.scrollIntoView({ block: 'center' });
    })()`);
    await wait(250);
    await cap('12c-设置页-版本不兼容提醒');
  } catch (e) { console.log('WARN_SHOT_ERR ' + e); }

  // 我的设备截图（模拟记录过手机与另一台电脑）
  let devUiRes = { ok: false };
  try {
    await exec(`window.__yiriGo('settings')`);
    await wait(500);
    devUiRes = await exec(`(() => {
      syncStatusCache = Object.assign({}, syncStatusCache || {}, {
        enabled: true, running: true, appVersion: '1.6.0', syncVersion: 1,
        statusText: '在线 1 台 · 上次 12:30', message: '已同步（1 台）',
        warning: '',
        devices: [
          { id: 'dev:111111', name: '小江的手机', kind: 'WiFi', lastAt: Date.now() - 600000, timeText: '1月1日 12:20' },
          { id: 'dev:222222', name: '宿舍电脑', kind: 'WiFi', lastAt: Date.now() - 86400000, timeText: '12月31日 21:05' }
        ]
      });
      updateSyncStatusDom();
      const dl = document.getElementById('syncDevicesList');
      if (dl) dl.scrollIntoView({ block: 'center' });
      return { ok: !!dl && dl.innerText.includes('小江的手机') && dl.innerText.includes('上次连接：') && document.getElementById('syncDevicesList').innerText.includes('12月31日 21:05') };
    })()`);
    await wait(250);
    await cap('12d-设置页-我的设备');
    log('DEVICE_UI', devUiRes);
  } catch (e) { console.log('DEV_SHOT_ERR ' + e); }

  // 数据保存检查
  const saved = loadData();
  log('SAVE', { tasks: saved.tasks.length, notes: saved.notes.length, floatEnabled: !!saved.settings.floatEnabled, version: saved.version });

  // 汇总
  const pass = !!(todoUiRes && todoUiRes.ok) && !!(dayFollowRes && dayFollowRes.ok) && !!(taskDefaultRes && taskDefaultRes.ok) && !!(doneGroupRes && doneGroupRes.foldedOk && doneGroupRes.openOk && doneGroupRes.foldedAgain) && !!(infoRes && infoRes.ok) && !!(keepRes && keepRes.hiddenOk && keepRes.shownAgain) &&
    !!(dragRes && dragRes.ok) && !!(dragBackRes && dragBackRes.ok) && !!(quickRes && quickRes.ok) && !!(batchRes && batchRes.ok) && !!(overdueRes && overdueRes.ok) &&
    !!(tlDay && tlDay.blocks > 0 && tlDay.nowLine && tlDay.tabs === 4 && tlDay.scrollTop > 0) && !!(reviewRes && reviewRes.ok) && !!(todoEditRes && todoEditRes.ok) &&
    !!(tl3 && tl3.cols === 3) && !!(tlWeek && tlWeek.cols === 7 && tlWeek.scrollTop > 0) && !!(tlMonth && tlMonth.cells >= 28 && tlMonth.bars >= 1) &&
    !!(tlPlan && tlPlan.hasPlan && tlPlan.grouped > 0 && tlPlan.byTime > 0) && !!(tlBack && tlBack.blocks > 0) &&
    !!(timerRes && timerRes.ok) && !!(completeRes && completeRes.ok) && !!(swipeDone && swipeDone.marked && !swipeDone.done && swipeDone.doneRecs === 0) &&
    !!(cascadeRes && cascadeRes.allMarked && cascadeRes.doneRecs === 0) && !!(menuRes && menuRes.done && menuRes.hasConfirm && menuRes.noMarkItem) && !!(dragTaskRes && dragTaskRes.parentId === dragTaskRes.expected) &&
    !!(noteRes && noteRes.created && noteRes.filtered === 1 && noteRes.marks > 0) && !!(attRes && attRes.loaded && attRes.previewOk && attRes.zoomOk) && !!(docNoteRes && docNoteRes.ok) &&
    !!(floatCompleteRes && floatCompleteRes.done && (floatCompleteRes.bodyMarked === null || floatCompleteRes.bodyMarked === true) && floatCompleteRes.uiDone) &&
    !!(setRes && setRes.afterHour === 8 && setRes.width === 440 && setRes.opacity === 0.6 && setRes.toggleOk && setRes.keepToggleOk) && !!(floatStyle && floatStyle.width === 440 && Math.abs(Number(floatStyle.opacity) - 0.6) < 0.02) && dset.settings.overdueAuto === true && dset.settings.keepAlive === true && dset.settings.autoStart === true && saved.notes.length >= 4;
  results.SUMMARY = { pass };
  console.log('TEST SUMMARY pass=' + pass);
  try { fs.writeFileSync(path.join(outDir, 'test-results.json'), JSON.stringify(results, null, 2), 'utf8'); } catch (e) {}
  app.exit(pass ? 0 : 1);
}

// ---------------- 生命周期 ----------------

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  app.on('second-instance', () => { showMainWindow(); });

  if (process.env.YIRI_DEBUG) {
    process.on('unhandledRejection', (e) => console.log('UNHANDLED_REJECTION', e && e.stack || e));
    process.on('uncaughtException', (e) => console.log('UNCAUGHT_EXCEPTION', e && e.stack || e));
  }
  app.whenReady().then(() => {
    if (process.platform === 'win32') app.setAppUserModelId('com.yiri.days.pc');
    Menu.setApplicationMenu(null);
    ensurePaths();
    const initial = loadData();
    writeData(initial); // 迁移：给旧数据补齐同步用 uuid / rev 等字段并落盘

    protocol.handle('yiri-att', (request) => {
      try {
        const u = new URL(request.url);
        const p = u.searchParams.get('p') || '';
        if (!p || !fs.existsSync(p)) return new Response('Not found', { status: 404 });
        return net.fetch(pathToFileURL(p).toString());
      } catch (e) {
        return new Response('Bad request', { status: 400 });
      }
    });
    protocol.handle('yiri-diary', (request) => {
      try {
        const u = new URL(request.url);
        const id = u.searchParams.get('u') || '';
        if (!diaryKey || !/^[a-zA-Z0-9_-]+$/.test(id)) return new Response('Locked', { status: 404 });
        const f = sync.diaryMediaPath(diaryMediaDir, id);
        if (!fs.existsSync(f)) return new Response('Not found', { status: 404 });
        const bytes = diaryCrypto.decryptBytes(diaryKey, fs.readFileSync(f));
        if (!bytes) return new Response('Bad', { status: 404 });
        let ct = 'image/jpeg';
        if (bytes.length >= 4 && bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47) ct = 'image/png';
        else if (bytes.length >= 3 && bytes[0] === 0x47 && bytes[1] === 0x49 && bytes[2] === 0x46) ct = 'image/gif';
        else if (bytes.length >= 12 && bytes.toString('ascii', 8, 12) === 'WEBP') ct = 'image/webp';
        return new Response(bytes, { status: 200, headers: { 'Content-Type': ct, 'Cache-Control': 'no-store' } });
      } catch (e) { return new Response('Bad', { status: 400 }); }
    });

    syncEngine = new SyncEngine({
      dataDir, attachDir, mediaDir: diaryMediaDir,
      loadData: () => loadData(),
      saveMergedData: (data) => {
        const before = loadData();
        const saved = writeData(data);
        const a0 = before.diaryAuth, a1 = saved.diaryAuth;
        if (diaryKey && a0 && a1 && (a0.hash !== a1.hash || Number(a0.ver) !== Number(a1.ver))) diaryKey = null;
        broadcastData(saved, true);
        return saved;
      },
      onStatus: (st) => {
        if (mainWin && !mainWin.isDestroyed() && mainWin.webContents) mainWin.webContents.send('sync:status', st);
      }
    });
    setupIpc();
    createMainWindow();
    setupTray();
    applyLoginItem(initial.settings.autoStart !== false);
    syncEngine.applyConfig(loadData());

    mainWin.webContents.once('did-finish-load', () => {
      const data = loadData();
      if (data.settings.floatEnabled) {
        setFloatVisible(true, false);
      }
      if (mainWin && mainWin.webContents) mainWin.webContents.send('sync:status', syncEngine.snapshot());
      if (process.env.YIRI_SYNC_SHOT_DIR) {
        runSyncAutomation(process.env.YIRI_SYNC_SHOT_DIR).catch(err => {
          console.error('SYNC AUTOMATION FAIL', err);
          app.exit(1);
        });
      } else if (process.env.YIRI_SHOT_DIR) {
        runAutomation(process.env.YIRI_SHOT_DIR).catch(err => {
          console.error('AUTOMATION FAIL', err);
          app.exit(1);
        });
      }
    });

    app.on('activate', () => {
      if (BrowserWindow.getAllWindows().length === 0) createMainWindow();
    });
  });

  app.on('before-quit', () => {
    app.isQuitting = true;
    if (floatWin && !floatWin.isDestroyed()) { try { floatWin.destroy(); } catch (_) {} }
  });

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') app.quit();
  });
}