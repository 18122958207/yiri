const { app, BrowserWindow, ipcMain, dialog, shell, Tray, Menu, nativeImage, protocol, net, screen } = require('electron');
const path = require('path');
const fs = require('fs');
const { pathToFileURL } = require('url');

const APP_NAME = '一日';
const APP_VERSION = '1.0.0';

protocol.registerSchemesAsPrivileged([
  { scheme: 'yiri-att', privileges: { standard: true, secure: true, supportFetchAPI: true, bypassCSP: true } }
]);

let mainWin = null;
let floatWin = null;
let tray = null;
let dataDir = '';
let dataFile = '';
let attachDir = '';
let floatState = { visible: false };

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
    timer: null,
    settings: {
      dayStartHour: 6,
      accent: '#1f6fff',
      floatEnabled: false,
      floatWidth: 380,
      floatOpacity: 0.96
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
  out.settings = Object.assign(d.settings, raw.settings || {});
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
  });
  out.notes.forEach(n => {
    if (!Array.isArray(n.attachments)) n.attachments = [];
    if (!n.createdMs) n.createdMs = nowMs();
    if (!n.updatedMs) n.updatedMs = n.createdMs;
  });
  let maxId = 0;
  const scan = arr => arr.forEach(x => { if (typeof x.id === 'number' && x.id > maxId) maxId = x.id; });
  scan(out.tasks); scan(out.notes); scan(out.records); scan(out.sessions);
  if (!out.nextId || out.nextId <= maxId) out.nextId = maxId + 1;
  return out;
}

function ensurePaths() {
  dataDir = app.getPath('userData');
  dataFile = path.join(dataDir, 'data.json');
  attachDir = path.join(dataDir, 'attachments');
  fs.mkdirSync(dataDir, { recursive: true });
  fs.mkdirSync(attachDir, { recursive: true });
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

function setMarkedSubtree(data, rootId, marked) {
  const root = data.tasks.find(t => t.id === rootId);
  if (!root) return;
  const walk = t => {
    t.marked = marked;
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
    const s = {
      id: data.nextId++,
      taskId: timer.taskId,
      title: t.title,
      startMs: timer.startedAt || nowMs() - elapsed,
      endMs: nowMs(),
      durMs: elapsed
    };
    data.sessions.push(s);
  }
  data.timer = null;
}

function toggleCompleteInData(data, taskId) {
  const t = data.tasks.find(x => x.id === taskId);
  if (!t) return false;
  if (t.isBody === 1) {
    // 本体任务的完成入口只在任务条点击后的菜单里，悬浮窗不直接完成本体
    return false;
  }
  const now = nowMs();
  const target = !t.done;
  t.done = target;
  t.doneAt = target ? now : null;
  if (data.timer && data.timer.taskId === t.id) stopTimerFor(data, t.id);
  data.records.push({
    id: data.nextId++,
    kind: target ? 'done' : 'undone',
    taskId: t.id,
    title: t.title,
    ts: now,
    detail: target ? '完成' : '取消完成'
  });
  // 衍生待办完成 / 取消完成 → 本体标记 / 取消标记（连同子任务）
  if (t.originId && t.originId > 0) {
    const b = data.tasks.find(x => x.id === t.originId && x.isBody === 1);
    if (b) {
      setMarkedSubtree(data, b.id, target);
      if (b.cycle && b.cycle > 0) b.lastDoneMs = target ? now : 0;
    }
  }
  // 完成后移除该任务派生的逾期红色待办
  if (target) {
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
  mainWin = new BrowserWindow({
    width: 1180,
    height: 840,
    minWidth: 980,
    minHeight: 660,
    title: APP_NAME,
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
  mainWin.loadFile(path.join(__dirname, 'index.html'));
  mainWin.on('closed', () => { mainWin = null; });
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

function setupTray() {
  try {
    const iconPath = path.join(__dirname, 'assets', 'icon.png');
    if (!fs.existsSync(iconPath)) return;
    const img = nativeImage.createFromPath(iconPath).resize({ width: 16, height: 16 });
    tray = new Tray(img);
    tray.setToolTip('一日 · 电脑版');
    tray.setContextMenu(Menu.buildFromTemplate([
      { label: '打开一日', click: () => showMainWindow() },
      { label: '显示悬浮窗', click: () => setFloatVisible(true, true) },
      { label: '隐藏悬浮窗', click: () => setFloatVisible(false, true) },
      { type: 'separator' },
      { label: '退出', click: () => { app.isQuitting = true; app.quit(); } }
    ]));
    tray.on('double-click', () => showMainWindow());
  } catch (e) { /* 无托盘环境忽略 */ }
}

// ---------------- IPC ----------------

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
    const saved = writeData(data);
    // 主界面发起的保存：只需同步给悬浮窗
    if (floatWin && !floatWin.isDestroyed() && floatWin.webContents) {
      floatWin.webContents.send('data:changed', saved);
    }
    return saved;
  });

  ipcMain.handle('float:setEnabled', (event, on) => setFloatVisible(on, true));

  ipcMain.on('float:complete', (event, taskId) => {
    const data = loadData();
    if (toggleCompleteInData(data, Number(taskId))) {
      const saved = writeData(data);
      broadcastData(saved, true);
      if (floatWin && !floatWin.isDestroyed()) floatWin.webContents.send('data:changed', saved);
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
    return { ok: !!(t && t.inTodo === 0 && inFreeZone), inTodo: t && t.inTodo, forDay: t && t.forDay, inFreeZone };
  })()`);
  log('TODO_DRAG_BACK', dragBackRes);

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
  await wait(500);
  await cap('3-任务页');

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
    const today = dayStart(Date.now());
    const recs = s2.records.filter(r => r.kind === 'done' && r.taskId === parent.id);
    return { allMarked: sub.every(t => t.marked && !t.done), count: sub.length, progress: taskProgress(s2.tasks.find(t => t.id === parent.id)), doneRecs: recs.length };
  })()`);
  log('CASCADE', cascadeRes);
  await cap('6-任务页-父任务标记全部子任务');

  // 菜单完成本体任务
  const menuRes = await exec(`(async () => {
    const s = window.__yiriState();
    const t = s.tasks.find(x => x.isBody === 1 && x.title.startsWith('信号与系统'));
    const row = document.querySelector('.task-row[data-task-id="' + t.id + '"]');
    row.click();
    await new Promise(r => setTimeout(r, 250));
    const pop = document.querySelector('.popup');
    const labels = pop ? [...pop.querySelectorAll('button')].map(b => b.textContent) : [];
    const doneBtn = pop ? [...pop.querySelectorAll('button')].find(b => b.textContent === '完成') : null;
    if (doneBtn) doneBtn.click();
    await new Promise(r => setTimeout(r, 300));
    const hasConfirm = !!document.getElementById('confirmOk');
    const okBtn = document.getElementById('confirmOk'); if (okBtn) okBtn.click();
    await new Promise(r => setTimeout(r, 500));
    const s2 = window.__yiriState();
    const t2 = s2.tasks.find(x => x.id === t.id);
    return { labels, hasConfirm, done: t2.done, marked: t2.marked };
  })()`);
  log('MENUDONE', menuRes);
  await cap('7-任务页-菜单完成本体');

  // 长按拖动：把「错题 · 概率论假设检验」拖成「英语 · 二轮真题精读」的子任务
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
    window.dispatchEvent(new PointerEvent('pointerup', opt(b.left + b.width/2, b.top + b.height/2)));
    await new Promise(r => setTimeout(r, 500));
    const s2 = window.__yiriState();
    const src2 = s2.tasks.find(x => x.id === src.id);
    const dst2 = s2.tasks.find(x => x.id === dst.id);
    const drow = document.querySelector('.task-row[data-task-id="' + dst.id + '"]');
    return { parentId: src2.parentId, expected: dst.id, hint, srcMarked: src2.marked, dstMarked: dst2.marked, prog: taskProgress(dst2), fillW: drow ? drow.querySelector('.fill').style.width : null, bg: drow ? getComputedStyle(drow).backgroundColor : null, cls: drow ? drow.className : null };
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
    closeModal();
    return { cardOk, loaded: !!(img && img.naturalWidth > 0), previewOk, src: img ? img.getAttribute('src').slice(0, 20) : '' };
  })()`);
  log('ATTACH', attRes);
  await cap('9b-笔记页-附件图片');

  // 一日时间轴
  await exec(`window.__yiriGo('day')`);
  await wait(600);
  await cap('10-一日页-时间轴');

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
    return { afterHour, width: window.__yiriState().settings.floatWidth, opacity: window.__yiriState().settings.floatOpacity };
  })()`);
  await wait(400);
  const dset = loadData();
  let floatStyle = null;
  if (floatWin && !floatWin.isDestroyed()) {
    const b = floatWin.getBounds();
    const op = await floatWin.webContents.executeJavaScript("getComputedStyle(document.getElementById('card')).opacity", true);
    floatStyle = { width: b.width, height: b.height, opacity: op };
  }
  log('SETTINGS', { setRes, saved: { width: dset.settings.floatWidth, opacity: dset.settings.floatOpacity, hour: dset.settings.dayStartHour }, floatStyle });

  // 数据保存检查
  const saved = loadData();
  log('SAVE', { tasks: saved.tasks.length, notes: saved.notes.length, floatEnabled: !!saved.settings.floatEnabled, version: saved.version });

  // 汇总
  const pass = !!(dragRes && dragRes.ok) && !!(dragBackRes && dragBackRes.ok) && !!(timerRes && timerRes.ok) && !!(completeRes && completeRes.ok) && !!(swipeDone && swipeDone.marked && !swipeDone.done && swipeDone.doneRecs === 0) &&
    !!(cascadeRes && cascadeRes.allMarked && cascadeRes.doneRecs === 0) && !!(menuRes && menuRes.done && menuRes.hasConfirm) && !!(dragTaskRes && dragTaskRes.parentId === dragTaskRes.expected) &&
    !!(noteRes && noteRes.created && noteRes.filtered === 1 && noteRes.marks > 0) && !!(attRes && attRes.loaded && attRes.previewOk) &&
    !!(floatCompleteRes && floatCompleteRes.done && (floatCompleteRes.bodyMarked === null || floatCompleteRes.bodyMarked === true) && floatCompleteRes.uiDone) &&
    !!(setRes && setRes.afterHour === 8 && setRes.width === 440 && setRes.opacity === 0.6) && !!(floatStyle && floatStyle.width === 440 && Math.abs(Number(floatStyle.opacity) - 0.6) < 0.02) && saved.notes.length >= 3;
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

  app.whenReady().then(() => {
    if (process.platform === 'win32') app.setAppUserModelId('com.yiri.days.pc');
    Menu.setApplicationMenu(null);
    ensurePaths();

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

    setupIpc();
    createMainWindow();
    setupTray();

    mainWin.webContents.once('did-finish-load', () => {
      const data = loadData();
      if (data.settings.floatEnabled) {
        setFloatVisible(true, false);
      }
      if (process.env.YIRI_SHOT_DIR) {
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

  app.on('before-quit', () => { app.isQuitting = true; });

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') app.quit();
  });
}