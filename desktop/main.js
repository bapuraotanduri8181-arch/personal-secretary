const { app, BrowserWindow, ipcMain, Notification, dialog, shell, Tray, Menu, nativeImage } = require('electron');
const fs = require('fs');
const path = require('path');

if (!app.requestSingleInstanceLock()) { app.quit(); process.exit(0); }
app.setAppUserModelId('com.tbr.daily');

const DATA = () => path.join(app.getPath('userData'), 'tbr-day.json');
let data = { tasks: '[]', prefs: {}, alarms: [] };
try { data = { ...data, ...JSON.parse(fs.readFileSync(DATA(), 'utf8')) }; } catch (e) {}
let saveTimer = null;
function persist() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    try {
      fs.mkdirSync(path.dirname(DATA()), { recursive: true });
      fs.writeFileSync(DATA() + '.tmp', JSON.stringify(data));
      fs.renameSync(DATA() + '.tmp', DATA());
    } catch (e) {}
  }, 200);
}

let win = null, tray = null, quitting = false;
const ICON = path.join(__dirname, 'icon.png');

function createWindow(show) {
  win = new BrowserWindow({
    width: 480, height: 900, minWidth: 380, minHeight: 600,
    show: false, backgroundColor: '#ffffff', icon: ICON, autoHideMenuBar: true,
    title: "TBR's Day",
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: false }
  });
  win.setMenuBarVisibility(false);
  win.loadFile(path.join(__dirname, 'app', 'index.html'));
  win.once('ready-to-show', () => { if (show) win.show(); });
  // Closing the window keeps the app in the tray so reminders still ring.
  win.on('close', (e) => {
    if (!quitting) {
      e.preventDefault(); win.hide();
      if (!data.prefs._trayTip && Notification.isSupported()) {
        new Notification({ title: "TBR's Day is still running", body: 'Reminders will ring on time. Open it from the tray icon.', icon: ICON }).show();
        data.prefs._trayTip = '1'; persist();
      }
    }
  });
  win.webContents.setWindowOpenHandler(({ url }) => { if (/^https:/.test(url)) shell.openExternal(url); return { action: 'deny' }; });
}

function showWin(openDay) {
  if (!win) createWindow(true);
  win.show(); win.focus();
  if (openDay) win.webContents.executeJavaScript(`window.tbrOpenDay && window.tbrOpenDay(${JSON.stringify(openDay)})`).catch(() => {});
}

app.on('second-instance', () => showWin());
app.on('before-quit', () => { quitting = true; });
app.on('window-all-closed', (e) => { /* stay in tray */ });

app.whenReady().then(() => {
  const hidden = process.argv.includes('--hidden');
  createWindow(!hidden);
  try { app.setLoginItemSettings({ openAtLogin: true, args: ['--hidden'] }); } catch (e) {}
  tray = new Tray(nativeImage.createFromPath(ICON).resize({ width: 16, height: 16 }));
  tray.setToolTip("TBR's Day");
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: "Open TBR's Day", click: () => showWin() },
    { type: 'separator' },
    { label: 'Quit (reminders stop)', click: () => { quitting = true; app.quit(); } }
  ]));
  tray.on('click', () => showWin());
  scheduleAll();
  // Re-check timers every 10 minutes (covers sleep/wake and long gaps).
  setInterval(scheduleAll, 10 * 60 * 1000);
});

/* ---------- reminders ---------- */
let timers = [];
const fired = new Set();
function ring(o, openDay) {
  if (Notification.isSupported()) {
    const n = new Notification({ title: o.title || "TBR's Day", body: o.text || '', icon: ICON, silent: true, urgency: 'critical' });
    n.on('click', () => showWin(openDay));
    n.show();
  }
  if (win) win.webContents.send('ring', o.speak || '');
}
function scheduleAll() {
  timers.forEach(clearTimeout); timers = [];
  const now = Date.now();
  for (const o of data.alarms || []) {
    const key = o.id + '@' + o.at;
    if (fired.has(key)) continue;
    const d = o.at - now;
    if (d <= 0 && d > -2 * 60 * 1000) { fired.add(key); ring(o); continue; }  // just missed (e.g. waking up)
    if (d > 0 && d <= 2147483000) timers.push(setTimeout(() => { fired.add(key); ring(o); }, d));
  }
  // 9 pm "plan tomorrow"
  const p = new Date(); p.setHours(21, 0, 0, 0);
  if (p.getTime() <= now) p.setDate(p.getDate() + 1);
  timers.push(setTimeout(() => {
    ring({ title: data.prefs.plan_title || 'Plan tomorrow', text: data.prefs.plan_text || "Sir, tell me tomorrow's works and timings.", speak: '' }, 'tom');
    setTimeout(scheduleAll, 2000);
  }, p.getTime() - now));
}

/* ---------- bridge ---------- */
const syncHandlers = {
  load: () => data.tasks || '[]',
  getPref: (k) => (data.prefs['p_' + k] || '')
};
ipcMain.on('bridge-sync', (e, name, args) => {
  try { e.returnValue = syncHandlers[name] ? syncHandlers[name](...args) : ''; } catch (err) { e.returnValue = ''; }
});
const js = (code) => { if (win) win.webContents.executeJavaScript(code).catch(() => {}); };
const handlers = {
  save: (json) => { data.tasks = json; persist(); },
  setPref: (k, v) => {
    data.prefs['p_' + k] = v;
    if (k === 'plan_title' || k === 'plan_text') data.prefs[k] = v;
    persist();
  },
  syncAlarms: (json) => { try { data.alarms = JSON.parse(json); } catch (e) { data.alarms = []; } persist(); scheduleAll(); },
  testAlarm: (json) => { try { const o = JSON.parse(json); setTimeout(() => ring(o), Math.max(0, o.at - Date.now())); } catch (e) {} },
  saveFile: async (name, b64, mime) => {
    try {
      const r = await dialog.showSaveDialog(win, { defaultPath: path.join(app.getPath('documents'), name) });
      if (r.canceled || !r.filePath) { js('window.onSaved && window.onSaved(null)'); return; }
      fs.writeFileSync(r.filePath, Buffer.from(b64, 'base64'));
      js('window.onSaved && window.onSaved(true)');
      shell.openPath(r.filePath);
    } catch (e) { js('window.onSaved && window.onSaved(false)'); }
  },
  scanPhoto: async (key) => {
    try {
      const r = await dialog.showOpenDialog(win, { title: 'Choose a photo of your list', properties: ['openFile'],
        filters: [{ name: 'Photos', extensions: ['jpg', 'jpeg', 'png', 'webp', 'heic', 'bmp'] }] });
      if (r.canceled || !r.filePaths.length) { js('window.onScanCancel && window.onScanCancel()'); return; }
      let img = nativeImage.createFromPath(r.filePaths[0]);
      if (img.isEmpty()) throw new Error('This photo could not be opened. Try a JPG or PNG.');
      const s = img.getSize();
      if (Math.max(s.width, s.height) > 1800) img = s.width >= s.height ? img.resize({ width: 1800 }) : img.resize({ height: 1800 });
      const out = await readList(key, img.toJPEG(85).toString('base64'));
      js(`window.onScan && window.onScan(${JSON.stringify(out)})`);
    } catch (e) {
      js(`window.onScanError && window.onScanError(${JSON.stringify(e.message || 'Something went wrong')})`);
    }
  }
};
ipcMain.on('bridge', (e, name, args) => { if (handlers[name]) handlers[name](...args); });

/* ---------- Gemini photo reading ---------- */
const MODELS = ['gemini-flash-latest', 'gemini-2.5-flash', 'gemini-flash-lite-latest', 'gemini-2.5-flash-lite'];
const PROMPT = `This photo shows a to-do list or a day's work plan, handwritten or printed, in Telugu, English or both mixed.
Read every work item on it, in order. For each item return:
- "title": the work, short and clear, kept in the same language and script it is written in. Fix obvious spelling only.
- "time": the start time if one is written next to it, as 24-hour "HH:MM" (read 11.30, 11:30 am, ఉదయం 11 etc.), otherwise null.
- "minutes": your realistic estimate of how many minutes this work takes for a busy business owner in India (meetings 30-60, phone calls 10-15, site visits 60-120, bank work 45, travel as needed). Use a written duration if there is one.
Ignore headings, dates and crossed-out items. Return only JSON: {"works":[{"title":"...","time":null,"minutes":30}]}`;
async function readList(key, b64) {
  if (!key) throw new Error('Add your Gemini key in Settings first.');
  const body = JSON.stringify({
    contents: [{ parts: [{ text: PROMPT }, { inline_data: { mime_type: 'image/jpeg', data: b64 } }] }],
    generationConfig: { responseMimeType: 'application/json', temperature: 0.2 }
  });
  let last = 'Gemini did not answer. Check the internet and try again.';
  for (const m of MODELS) {
    let res, text;
    try {
      res = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${m}:generateContent`, {
        method: 'POST', headers: { 'Content-Type': 'application/json', 'x-goog-api-key': key }, body,
        signal: AbortSignal.timeout(90000)
      });
      text = await res.text();
    } catch (e) { last = 'No internet, or Gemini did not answer. Try again.'; continue; }
    if (res.ok) {
      const parts = JSON.parse(text)?.candidates?.[0]?.content?.parts || [];
      let raw = parts.map(p => p.text || '').join('').trim().replace(/^```json/, '').replace(/^```/, '').replace(/```$/, '').trim();
      const j = JSON.parse(raw);
      return JSON.stringify(Array.isArray(j) ? { works: j } : j);
    }
    if (res.status === 400 && /API_KEY/i.test(text)) throw new Error('The Gemini key is not valid. Check it in Settings.');
    if (res.status === 401 || res.status === 403) throw new Error(`The Gemini key is not valid (${res.status}). Check it in Settings.`);
    if (res.status === 404 || res.status === 429 || res.status >= 500) { last = `Gemini is busy (${res.status}). Try again in a minute.`; continue; }
    throw new Error(`Gemini error ${res.status}: ${text.slice(0, 160)}`);
  }
  throw new Error(last);
}
