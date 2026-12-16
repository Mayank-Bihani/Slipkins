// Installs the debug APK on a running Android emulator, launches it and plays a little.
// Real swipes go through adb; the page state is read over WebView DevTools (debug builds only).
// Used by .github/workflows/emulator-check.yml. Writes screenshots and a log to emulator-check/.
const { execFileSync } = require('child_process');
const fs = require('fs');
const APP = 'com.mayankbihani.slipkins', OUT = 'emulator-check';
fs.mkdirSync(OUT, { recursive: true });
const adb = (...a) => execFileSync('adb', a, { encoding: 'utf8', maxBuffer: 256 << 20 });
const sleep = ms => new Promise(r => setTimeout(r, ms));
const lines = [];
const say = s => { console.log(s); lines.push(s); };
let fails = 0;
const ok = (c, m) => { say((c ? 'ok   ' : 'FAIL ') + m); if (!c) fails++; };
const shot = n => fs.writeFileSync(`${OUT}/${n}.png`, execFileSync('adb', ['exec-out', 'screencap', '-p'], { maxBuffer: 64 << 20 }));
const done = () => { fs.writeFileSync(`${OUT}/log.txt`, lines.join('\n') + '\n'); say(fails ? `${fails} FAILED` : 'ALL PASSED'); process.exit(fails ? 1 : 0); };

async function devtools() {
  let sock = null;
  for (let t = 0; t < 20 && !sock; t++) {
    const pid = adb('shell', 'pidof', APP).trim().split(/\s+/)[0];
    if (pid && adb('shell', 'cat', '/proc/net/unix').includes('webview_devtools_remote_' + pid)) sock = 'webview_devtools_remote_' + pid;
    if (!sock) await sleep(1000);
  }
  if (!sock) throw new Error('no WebView DevTools socket');
  try { adb('forward', '--remove', 'tcp:9222'); } catch (e) {}
  adb('forward', 'tcp:9222', 'localabstract:' + sock);
  let pages = [];
  for (let t = 0; t < 20 && !pages.length; t++) { try { pages = (await (await fetch('http://127.0.0.1:9222/json')).json()).filter(p => p.type === 'page'); } catch (e) {} if (!pages.length) await sleep(1000); }
  const ws = new WebSocket(pages[0].webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0; const pend = {};
  ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id && pend[m.id]) { pend[m.id](m); delete pend[m.id]; } };
  const send = (method, params = {}) => new Promise(r => { const i = ++id; pend[i] = r; ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async x => { const m = await send('Runtime.evaluate', { expression: x, returnByValue: true, awaitPromise: true }); if (m.result.exceptionDetails) throw new Error(x + ': ' + JSON.stringify(m.result.exceptionDetails)); return m.result.result.value; };
  return { ws, ev };
}
async function launch() {
  adb('shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity');
  await sleep(6000);
  return devtools();
}
const swipeUp = () => { const [w, h] = adb('shell', 'wm', 'size').match(/(\d+)x(\d+)/).slice(1).map(Number); adb('shell', 'input', 'swipe', String(w >> 1), String(Math.round(h * .6)), String(w >> 1), String(Math.round(h * .4)), '180'); };

(async () => {
  adb('install', '-r', 'slipkins-debug.apk');
  const vName = ((adb('shell', 'dumpsys', 'package', APP).match(/versionName=(\S+)/) || [0, '?'])[1]);
  say('installed versionName=' + vName);
  say('WebView: ' + ((adb('shell', 'dumpsys', 'webviewupdate').match(/Current WebView package \(name, version\): \(([^)]*)\)/) || [0, '?'])[1]));
  adb('shell', 'pm', 'clear', APP);
  adb('logcat', '-c');
  let { ws, ev } = await launch();
  ok(adb('shell', 'pidof', APP).trim() !== '', 'app starts and keeps running');
  shot('1-title');
  ok(await ev("!document.getElementById('title').hidden"), 'title screen shows');
  const ver = await ev("document.querySelector('#tVer') && document.querySelector('#tVer').textContent");
  ok((ver || '').trim() === 'v' + vName, 'version on the title screen matches the app (' + ver + ' vs ' + vName + ')');
  ok(await ev("getComputedStyle(document.body).fontFamily.length > 0 && document.fonts.check('600 20px Fredoka')"), 'bundled Fredoka font loads');

  // Play: level 1 is a lesson that needs one swipe up. Use a real swipe on the screen.
  await ev("document.getElementById('play').click()"); await sleep(1500);
  ok(await ev("!document.getElementById('game').hidden && window.slipkins.G.i === 0"), 'Play opens level 1');
  shot('2-level1');
  swipeUp(); await sleep(3000);
  const m1 = await ev('window.slipkins.G.moves');
  ok(m1 >= 1, 'a real swipe on the screen moves the Slipkins (moves: ' + m1 + ')');
  ok(/Lesson 1 done/.test(await ev("document.getElementById('panel').textContent")), 'level 1 is solved by that swipe');
  shot('3-level1-done');

  // Levels 2 to 6 by keyboard moves from the built-in solver, to reach coins and the win streak
  for (let k = 2; k <= 6; k++) {
    await ev("document.getElementById('oNext').click()"); await sleep(1200);
    const sol = await ev('solve(window.slipkins.G.L.g, window.slipkins.G.L.cr).sol');
    for (const d of sol) { await ev(`dispatchEvent(new KeyboardEvent('keydown', { key: ${JSON.stringify({ U: 'ArrowUp', D: 'ArrowDown', L: 'ArrowLeft', R: 'ArrowRight' }[d])}, bubbles: true }))`); await sleep(450); }
    await sleep(2200);
    ok(await ev(`window.slipkins.G.i === ${k - 1} && window.slipkins.G.done`), `level ${k} solved at par (${sol.length} moves)`);
  }
  await sleep(1500);
  shot('4-win-screen');
  ok(await ev("document.querySelectorAll('#panel .wbar').length >= 2"), 'level complete screen shows the progress bars');
  ok(await ev("!!document.querySelector('#panel .wrun')"), 'level complete screen shows the win streak');
  ok(await ev("window.slipkins.save.coins > 100"), 'coins earned: ' + await ev('window.slipkins.save.coins'));

  // Phone back button: level complete -> map
  adb('shell', 'input', 'keyevent', 'KEYCODE_BACK'); await sleep(1500);
  ok(await ev("!document.getElementById('map').hidden"), 'back button goes to the worlds map');
  const sum = await ev("document.getElementById('mapSum').textContent");
  ok(/of 180 solved/.test(sum), 'map counts 180 levels: ' + sum);
  ok(await ev("document.querySelectorAll('.lvb.hard').length") === 18, 'map shows 18 HARD levels');
  ok(await ev("document.querySelectorAll('#worlds .world').length") === 12, 'map shows 12 worlds');
  shot('5-map');
  if (!(await ev("document.getElementById('ov').hidden"))) { // the one-time starter offer may be showing over the map
    adb('shell', 'input', 'keyevent', 'KEYCODE_BACK'); await sleep(1200);
    ok(await ev("document.getElementById('ov').hidden && !document.getElementById('map').hidden"), 'back button closes the offer and stays on the map');
  }
  adb('shell', 'input', 'keyevent', 'KEYCODE_BACK'); await sleep(1200);
  ok(await ev("!document.getElementById('title').hidden"), 'back button on the map goes to the home screen');
  ok(adb('shell', 'pidof', APP).trim() !== '', 'app is still open after the back presses');

  // Saves survive closing the app
  const stars = await ev('window.slipkins.total()');
  ws.close(); adb('shell', 'am', 'force-stop', APP); await sleep(1500);
  ({ ws, ev } = await launch());
  ok(await ev('window.slipkins.total()') === stars && stars >= 6, `stars kept after the app is closed and opened again (${stars})`);
  shot('6-relaunch');

  const lc = adb('logcat', '-d');
  const crash = lc.split('\n').filter(l => /FATAL EXCEPTION|AndroidRuntime: .*Exception/.test(l));
  const jsErr = lc.split('\n').filter(l => /chromium.*Uncaught|Console.*Uncaught/.test(l));
  ok(!crash.length, 'no crash in the log' + (crash.length ? ': ' + crash.slice(0, 3).join(' | ') : ''));
  ok(!jsErr.length, 'no page errors in the log' + (jsErr.length ? ': ' + jsErr.slice(0, 3).join(' | ') : ''));
  fs.writeFileSync(`${OUT}/logcat.txt`, lc);
  ws.close(); done();
})().catch(e => { ok(false, 'check stopped: ' + e.message); try { shot('error'); } catch (x) {} done(); });
