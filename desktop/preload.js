// Gives the planner page the same "Android" bridge the phone app has, backed by the desktop app.
const { contextBridge, ipcRenderer } = require('electron');
const path = require('path');

const call = (name, ...args) => ipcRenderer.send('bridge', name, args);
const ask = (name, ...args) => ipcRenderer.sendSync('bridge-sync', name, args);

contextBridge.exposeInMainWorld('Android', {
  platform: () => 'desktop',
  load: () => ask('load'),
  save: (json) => call('save', json),
  getPref: (k) => ask('getPref', k),
  setPref: (k, v) => call('setPref', k, v),
  syncAlarms: (json) => call('syncAlarms', json),
  testAlarm: (json) => call('testAlarm', json),
  exactAllowed: () => true,
  openAlarmSettings: () => {},
  canPin: () => false,
  pinShortcut: () => {},
  listen: () => {},
  speak: (text) => speak(text),
  saveFile: (name, b64, mime) => call('saveFile', name, b64, mime),
  scanPhoto: (src, key) => call('scanPhoto', key)
});

function speak(text) {
  try {
    const s = window.speechSynthesis;
    s.cancel();
    const u = new SpeechSynthesisUtterance(text);
    const telugu = /[ఀ-౿]/.test(text);
    const voices = s.getVoices();
    const v = voices.find(x => telugu ? /^te/i.test(x.lang) : /en-IN/i.test(x.lang)) || voices.find(x => /^en/i.test(x.lang));
    if (v) u.voice = v;
    u.lang = telugu ? 'te-IN' : 'en-IN';
    s.speak(u);
  } catch (e) {}
}

// A reminder fired: play the chime, then speak it.
ipcRenderer.on('ring', (_e, speakText) => {
  try {
    const a = new Audio('file:///' + path.join(__dirname, 'chime.wav').replace(/\\/g, '/'));
    a.play().catch(() => {});
  } catch (e) {}
  if (speakText) setTimeout(() => speak(speakText), 2800);
});
