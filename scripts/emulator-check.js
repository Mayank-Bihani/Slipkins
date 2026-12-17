// Installs the debug APK on a running Android emulator, launches it and plays a little.
// Real swipes go through adb; the page state is read over WebView DevTools (debug builds only).
// Used by .github/workflows/emulator-check.yml. Writes screenshots and a log to emulator-check/.
const { execFileSync } = require('child_process');
const fs = require('fs');
const APP = 'com.neurodicted.slipkins', OUT = 'emulator-check';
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
  const pagesInfo = JSON.stringify(pages.map(p => [p.url.slice(-40), p.title, p.attached, JSON.parse(p.description || '{}').visible]));
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0; const pend = {};
  ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id && pend[m.id]) { pend[m.id](m); delete pend[m.id]; } };
  // every DevTools call gets a time limit, so a stalled page fails the check instead of hanging the job
  const send = (method, params = {}, ms = 30000) => new Promise((r, j) => { const i = ++id; const to = setTimeout(() => { delete pend[i]; j(new Error('DevTools gave no answer in ' + ms / 1000 + 's to ' + method + ' ' + String(params.expression || '').slice(0, 60))); }, ms); pend[i] = m => { clearTimeout(to); r(m); }; ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async x => { const m = await send('Runtime.evaluate', { expression: x, returnByValue: true, awaitPromise: true }); if (m.result.exceptionDetails) throw new Error(x + ': ' + JSON.stringify(m.result.exceptionDetails)); return m.result.result.value; };
  return { ws, ev, send, pages: pagesInfo };
}
// The WebView's DevTools socket sometimes accepts a connection but never answers; reconnect until a simple call works.
async function devtoolsReady() {
  for (let k = 1; k <= 4; k++) { const c = await devtools(); try { await c.send('Runtime.evaluate', { expression: '1', returnByValue: true }, 10000); return c; } catch (e) { say('DevTools not answering, reconnecting (' + k + '); pages: ' + c.pages); try { c.ws.close(); } catch (_) {} await sleep(3000); } }
  const sh = c => { try { return adb('shell', ...c); } catch (e) { return String(e.message).slice(0, 300); } };
  say('screen: ' + sh(['dumpsys', 'power']).split('\n').filter(l => /mWakefulness=|mHoldingDisplay/.test(l)).join(' ').trim());
  say('top activity: ' + sh(['dumpsys', 'activity', 'activities']).split('\n').filter(l => /topResumedActivity|mResumedActivity/.test(l)).join(' ').trim());
  say('busy: ' + sh(['top', '-b', '-n', '1']).split('\n').slice(4, 12).join(' | '));
  say('log: ' + adb('logcat', '-d').split('\n').filter(l => /chromium|Console|slipkins/i.test(l)).slice(-15).join(' | '));
  throw new Error('DevTools never answered');
}
async function launch() {
  // keep the screen on and unlocked: a stopped activity can freeze the WebView and its DevTools
  for (const c of [['svc', 'power', 'stayon', 'true'], ['input', 'keyevent', 'KEYCODE_WAKEUP'], ['wm', 'dismiss-keyguard']]) { try { adb('shell', ...c); } catch (e) {} }
  // ci=true keeps these test runs out of the real Firebase numbers; events still go to the log
  adb('shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity', '--ez', 'ci', 'true');
  await sleep(6000);
  return devtoolsReady();
}

// How moves animate in this WebView: frames per second, how many frames a slide lasts, the reduced-motion setting and any drawing error.
const motionProbe = key => `new Promise(res => { const s = window.slipkins; let frames = 0, live = 0, first = -1, lastA = -1; const t0 = performance.now();
  const f = () => { frames++; const tt = performance.now() - t0; if (s.G && s.G.anim) { live++; if (first < 0) { first = tt; window.__end = s.G.anim.end; } lastA = tt; } if (tt < 1000) requestAnimationFrame(f); else res(JSON.stringify({ fps: frames, slideFrames: live, slideMs: first < 0 ? 0 : Math.round(lastA - first), plannedMs: window.__end || 0, reduce: matchMedia('(prefers-reduced-motion: reduce)').matches, trail: s.save.trail, err: window.__tickErr || '' })); };
  requestAnimationFrame(f); setTimeout(() => dispatchEvent(new KeyboardEvent('keydown', { key: ${JSON.stringify(key)}, bubbles: true })), 60); })`;
// a slide that jumped shows 0 frames; one that glides shows about as many frames as fit in its planned length (the emulator draws slowly)
const glideFrames = m => Math.max(1, Math.floor(m.plannedMs * m.fps / 1000) - 2);
// v3.12 win screen layout: is an element fully visible above the pinned bottom row?
const clearOfBar = sel => `(() => { const p = document.getElementById('panel'), e = document.querySelector(${JSON.stringify(sel)}), bar = p.querySelector('.trow.stick'); if (!e) return 'missing'; const r = e.getBoundingClientRect(), pr = p.getBoundingClientRect(), b = bar.getBoundingClientRect(); return r.top >= pr.top && r.bottom <= b.top + 1 ? 'ok' : 'top ' + Math.round(r.top) + ' bottom ' + Math.round(r.bottom) + ' bar top ' + Math.round(b.top); })()`;
const homeOk = "(() => { const h = document.getElementById('oHome'); if (!h) return 'no Home'; if (!h.closest('.trow.stick')) return 'Home not in the pinned row'; const r = h.getBoundingClientRect(), t = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2); return r.top >= 0 && r.bottom <= innerHeight && (t === h || h.contains(t)) ? 'ok' : 'Home off screen, top ' + Math.round(r.top); })()";
const adShown = "(() => { const b = document.getElementById('oDbl'); if (!b) return 'no ad button'; if (!b.closest('.trow.stick')) return 'not in the pinned row'; const r = b.getBoundingClientRect(); const hit = [[.1, .5], [.5, .5], [.9, .5], [.5, .15], [.5, .85]].every(([fx, fy]) => { const t = document.elementFromPoint(r.left + r.width * fx, r.top + r.height * fy); return t === b || b.contains(t); }); return r.top >= 0 && r.bottom <= innerHeight && hit ? 'ok' : 'top ' + Math.round(r.top) + ' bottom ' + Math.round(r.bottom) + ' screen ' + innerHeight + (hit ? '' : ', partly covered'); })()";
const adOneLine = "(() => { const b = document.getElementById('oDbl'); if (!b) return 'no ad button'; const r = b.getBoundingClientRect(); return r.height < 62 && b.scrollWidth <= b.clientWidth + 1 ? 'ok' : 'height ' + Math.round(r.height) + ' text ' + b.scrollWidth + ' of ' + b.clientWidth + ': ' + b.textContent.trim(); })()";
// v3.14: what the app wrote to the log (game events, ads, reminder, push)
const tagLog = tag => adb('logcat', '-d', '-s', tag + ':*').split('\n').filter(l => l.includes(tag));
const events = () => tagLog('SlipkinsEvent').map(l => (l.match(/SlipkinsEvent: (\S+) ?(.*)$/) || [0, '', ''])).filter(m => m[1]).map(m => ({ name: m[1], p: m[2] }));
const hasEvent = (n, re) => events().some(e => e.name === n && (!re || re.test(e.p)));
const topActivity = () => { try { return adb('shell', 'dumpsys', 'activity', 'activities').split('\n').filter(l => /topResumedActivity|mResumedActivity/.test(l)).join(' '); } catch (e) { return ''; } };
// Shows a full-screen Google test ad through the game, closes it with the back key, and reports what the game was told.
async function fullscreenAd(ev, kind, label) {
  const before = tagLog('SlipkinsAds').length;
  await ev(`(() => { window.__adRes = 'none'; showAd(${JSON.stringify(kind)}, ${JSON.stringify(label)}, ok => window.__adRes = String(ok)); return 1; })()`);
  let sawAd = false, rewardAt = 0;
  const t0 = Date.now();
  while (Date.now() - t0 < 90000) {
    await sleep(3000);
    const top = topActivity(), onAd = /AdActivity/.test(top);
    if (onAd && !sawAd) { sawAd = true; shot(kind === 'rv' ? '8-rewarded-ad' : '9-interstitial-ad'); }
    if (!rewardAt && hasEvent('ad_reward')) rewardAt = Date.now();
    if (onAd) { // a rewarded test video has to play to the end before back closes it
      const waited = Date.now() - t0;
      if (kind !== 'rv' ? waited > 6000 : (rewardAt || waited > 45000)) adb('shell', 'input', 'keyevent', 'KEYCODE_BACK');
      continue;
    }
    if (!/MainActivity/.test(top)) continue;
    await sleep(1500);
    const r = await ev('window.__adRes');
    if (r !== 'none') return { r, sawAd, log: tagLog('SlipkinsAds').slice(before).map(l => l.replace(/^.*SlipkinsAds: /, '')).join(' | ') };
  }
  return { r: 'none', sawAd, top: topActivity(), log: tagLog('SlipkinsAds').slice(before).map(l => l.replace(/^.*SlipkinsAds: /, '')).join(' | ') };
}

const KEYS = { U: 'ArrowUp', D: 'ArrowDown', L: 'ArrowLeft', R: 'ArrowRight' };
const swipeUp = () => { const [w, h] = adb('shell', 'wm', 'size').match(/(\d+)x(\d+)/).slice(1).map(Number); adb('shell', 'input', 'swipe', String(w >> 1), String(Math.round(h * .6)), String(w >> 1), String(Math.round(h * .4)), '180'); };

(async () => {
  adb('install', '-r', 'slipkins-debug.apk');
  const vName = ((adb('shell', 'dumpsys', 'package', APP).match(/versionName=(\S+)/) || [0, '?'])[1]);
  say('installed versionName=' + vName);
  say('WebView: ' + ((adb('shell', 'dumpsys', 'webviewupdate').match(/Current WebView package \(name, version\): \(([^)]*)\)/) || [0, '?'])[1]));
  adb('shell', 'pm', 'clear', APP);
  try { adb('logcat', '-G', '16M'); } catch (e) {}
  adb('logcat', '-c');
  let { ws, ev, send } = await launch();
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
  await ev("(() => { window.__touch = []; ['pointerdown','pointermove','pointerup','pointercancel','touchstart','touchend'].forEach(t => addEventListener(t, e => { if (window.__touch.length < 40) window.__touch.push(t + (e.defaultPrevented ? '!' : '') + '@' + Math.round(e.clientY || (e.touches && e.touches[0] && e.touches[0].clientY) || 0)); }, true)); return 1; })()");
  swipeUp(); await sleep(3000);
  const m1 = await ev('window.slipkins.G.moves');
  if (m1 < 1) {
    say('after swipe: ' + await ev("JSON.stringify({ touch: window.__touch, anim: !!(window.slipkins.G && window.slipkins.G.anim), ov: document.getElementById('ov').hidden, ad: document.getElementById('ad').hidden, err: window.__tickErr || '', screen: document.querySelector('#game').hidden })"));
    swipeUp(); await sleep(3000); say('second swipe moves: ' + await ev('window.slipkins.G.moves') + ' ' + await ev('JSON.stringify(window.__touch.slice(-12))'));
  }
  ok(m1 >= 1, 'a real swipe on the screen moves the Slipkins (moves: ' + m1 + ')');
  ok(/Lesson 1 done/.test(await ev("document.getElementById('panel').textContent")), 'level 1 is solved by that swipe');
  shot('3-level1-done');

  // Levels 2 to 6 by keyboard moves from the built-in solver, to reach coins and the win streak
  for (let k = 2; k <= 6; k++) {
    await ev("document.getElementById('oNext').click()"); await sleep(1200);
    let sol = await ev('solve(window.slipkins.G.L.g, window.slipkins.G.L.cr).sol');
    if (k === 2) { const m = JSON.parse(await ev(motionProbe(KEYS[sol[0]]))); say('motion with animations off: ' + JSON.stringify(m)); ok(!m.err, 'no drawing error while a Slipkin slides' + (m.err ? ': ' + m.err : '')); ok(m.slideFrames >= glideFrames(m), `a slide glides over its full length with animations off (${m.slideFrames} frames over ${m.slideMs} of ${m.plannedMs} ms at ${m.fps} fps)`); await sleep(1500); sol = sol.slice(1); }
    for (const d of sol) { await ev(`dispatchEvent(new KeyboardEvent('keydown', { key: ${JSON.stringify({ U: 'ArrowUp', D: 'ArrowDown', L: 'ArrowLeft', R: 'ArrowRight' }[d])}, bubbles: true }))`); await sleep(450); }
    await sleep(2200);
    ok(await ev(`window.slipkins.G.i === ${k - 1} && window.slipkins.G.done`), `level ${k} solved at par (${sol.length} moves)`);
  }
  await sleep(1500);
  shot('4-win-screen');
  ok(await ev("document.querySelectorAll('#panel .wbar').length >= 2"), 'level complete screen shows the progress bars');
  ok(await ev("!!document.querySelector('#panel .wrun')"), 'level complete screen shows the win streak');
  ok(await ev("window.slipkins.save.coins > 100"), 'coins earned: ' + await ev('window.slipkins.save.coins'));

  // The Next level button must be on screen without scrolling, on this phone and at iPhone size inside the Claude app
  const nextOnScreen = "(() => { const b = document.getElementById('oNext'); if (!b) return 'no button'; const r = b.getBoundingClientRect(), h = innerHeight; const t = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2); return r.top >= 0 && r.bottom <= h && (t === b || b.contains(t)) ? 'ok' : 'top ' + Math.round(r.top) + ' bottom ' + Math.round(r.bottom) + ' screen ' + h; })()";
  ok(await ev(nextOnScreen) === 'ok', 'Next level button is on screen on the win screen: ' + await ev(nextOnScreen));
  for (const [wd, ht] of [[390, 664], [375, 560]]) {
    await send('Emulation.setDeviceMetricsOverride', { width: wd, height: ht, deviceScaleFactor: 3, mobile: true });
    await sleep(600);
    await ev("document.getElementById('panel').scrollTop = 0"); await sleep(200);
    ok(await ev(homeOk) === 'ok', `Home is pinned with the bottom buttons at ${wd}x${ht}: ` + await ev(homeOk));
    ok(await ev(adShown) === 'ok', `Watch ad button is pinned above the bottom buttons, fully on screen and not covered, at ${wd}x${ht}: ` + await ev(adShown));
    ok(await ev(adOneLine) === 'ok', `Watch ad label fits on one line at ${wd}x${ht}: ` + await ev(adOneLine));
    // make the win screen as tall as it gets: a world opening, a new hat and a feature unlock on top of the bars
    await ev("(() => { const p = document.getElementById('panel'), row = p.querySelector('.trow'); if (!p.querySelector('.unl.xtra')) for (let k = 0; k < 3; k++) { const u = document.createElement('div'); u.className = 'unl xtra'; u.innerHTML = '<div class=\"wnum\" style=\"background:#cf3c55\">' + (k + 6) + '</div><div><b>Summit Storm is open</b><span>Three Slipkins and every trick at once.</span></div>'; p.insertBefore(u, p.querySelector('.earn') || row); } p.scrollTop = 0; return 1; })()");
    await sleep(400);
    ok(await ev(nextOnScreen) === 'ok', `Next level button is on screen at ${wd}x${ht} with a very tall win screen: ` + await ev(nextOnScreen));
    ok(await ev(clearOfBar('#panel .unl')) === 'ok', `a new world or hat note shows without scrolling at ${wd}x${ht}: ` + await ev(clearOfBar('#panel .unl')));
    ok(await ev("(() => { const n = document.querySelector('#panel .unl.xtra .wnum').getBoundingClientRect(); return Math.abs(n.width - n.height) < 2; })()"), `world badge stays round at ${wd}x${ht}`);
    if (ht === 560) { // a real finger swipe up on the win screen scrolls it (v3.11: the game used to block this during a level)
      const r = JSON.parse(await ev("(() => { const p = document.getElementById('panel'); p.scrollTop = 0; const b = p.getBoundingClientRect(); return JSON.stringify({ x: Math.round(b.left + b.width / 2), y: Math.round(b.top + b.height * 0.6), room: p.scrollHeight - p.clientHeight }); })()"));
      const tp = y => [{ x: r.x, y }];
      await send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: tp(r.y) });
      for (let k = 1; k <= 8; k++) { await send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: tp(r.y - k * 22) }); await sleep(16); }
      await send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] }); await sleep(700);
      const top = await ev("document.getElementById('panel').scrollTop");
      say(`win screen scroll: room ${r.room}px, scrolled ${top}px`);
      ok(r.room <= 0 || top > 0, `the win screen scrolls with a finger swipe at ${wd}x${ht} (scrolled ${top}px of ${r.room}px)`);
      ok(await ev(homeOk) === 'ok', `Home stays on screen after scrolling the win screen at ${wd}x${ht}: ` + await ev(homeOk));
    }
    const pic = await send('Page.captureScreenshot', { format: 'png' });
    if (pic.result && pic.result.data) fs.writeFileSync(`${OUT}/4b-win-${wd}x${ht}.png`, Buffer.from(pic.result.data, 'base64'));
  }
  await ev("document.querySelectorAll('#panel .unl.xtra').forEach(u => u.remove()), 1");
  await send('Emulation.setDeviceMetricsOverride', { width: 375, height: 560, deviceScaleFactor: 3, mobile: true }); await sleep(600);
  { await ev("document.getElementById('panel').scrollTop = 400"); const was = await ev("document.getElementById('panel').scrollTop");
    await ev("document.getElementById('oAgain').click()"); await sleep(1200);
    const sol = await ev('solve(window.slipkins.G.L.g, window.slipkins.G.L.cr).sol');
    for (const d of sol) { await ev(`dispatchEvent(new KeyboardEvent('keydown', { key: ${JSON.stringify('')} || ${JSON.stringify(KEYS)}[${JSON.stringify(d)}], bubbles: true }))`); await sleep(450); }
    let t = 0; while (await ev("document.getElementById('ov').hidden") && t++ < 20) await sleep(300);
    await sleep(800);
    const top = await ev("document.getElementById('panel').scrollTop");
    ok(was > 0 && top === 0 && await ev(clearOfBar('#panel h2')) === 'ok', `the next win screen opens at the top with its title showing (was scrolled ${was}px, now ${top}px)`); }
  // v3.13: "On to <world>" on the world cleared screen stays on one line for every world name, on small phones too
  for (const [wd, ht] of [[360, 640], [375, 560], [320, 568]]) {
    await send('Emulation.setDeviceMetricsOverride', { width: wd, height: ht, deviceScaleFactor: 3, mobile: true }); await sleep(500);
    const res = JSON.parse(await ev(`(() => { const out = []; const nb = document.querySelector('#panel .trow.stick .pill:not(.phomeb):not(.alt):not(.wad)'), again = document.getElementById('oAgain'); if (!nb) return '[["no main button"]]'; const keep = nb.textContent, keepS = nb.dataset.short, keepA = again.textContent, keepAS = again.dataset.short; again.textContent = 'Try for 3 stars'; again.dataset.short = 'Retry'; delete again.dataset.long;
      const names = ${JSON.stringify(['Thin Ice', 'Berry Hollow', 'Glacier Gorge', 'Aurora Fields', 'Summit Storm', 'Windy Pass', 'Portal Peaks', 'Crackle Lake', 'Gatehouse', 'Ice Quarry', 'Frost Crown'])};
      const one = b => { const r = b.getBoundingClientRect(); return r.height < 62 && b.scrollWidth <= b.clientWidth + 1 && r.right <= innerWidth; };
      for (const n of names) { nb.textContent = 'On to ' + n; nb.dataset.short = 'Next world'; delete nb.dataset.long; window.slipkins.fitPills(); out.push([n, nb.textContent, nb.style.fontSize || '17px', one(nb), one(again), again.textContent + ' ' + (again.style.fontSize || '15px')]); }
      again.textContent = keepA; again.dataset.short = keepAS; delete again.dataset.long; nb.textContent = keep; if (keepS) nb.dataset.short = keepS; else delete nb.dataset.short; delete nb.dataset.long; window.slipkins.fitPills(); return JSON.stringify(out); })()`));
    const bad = res.filter(r => !r[3] || !r[4]);
    say(`world buttons at ${wd}x${ht}: ` + res.map(r => r[1] + ' ' + r[2] + ' / ' + r[5]).join(', '));
    ok(!bad.length, `"On to" each world stays on one line at ${wd}x${ht}` + (bad.length ? ': ' + JSON.stringify(bad) : ''));
    say(`world names shown in full at ${wd}x${ht}: ${res.filter(r => r[1] !== 'Next world').length} of 11`);
  }
  await send('Emulation.clearDeviceMetricsOverride'); await sleep(600);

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
  for (const k of ['window_animation_scale', 'transition_animation_scale', 'animator_duration_scale']) adb('shell', 'settings', 'put', 'global', k, '1');
  ({ ws, ev, send } = await launch());
  ok(await ev('window.slipkins.total()') === stars && stars >= 6, `stars kept after the app is closed and opened again (${stars})`);
  shot('6-relaunch');
  await ev("document.getElementById('play').click()"); await sleep(1500);
  if (!(await ev('!!(window.slipkins.G)'))) { await ev("(() => { const b = document.querySelector('.lvb[data-i=\"6\"]'); b && b.click(); return 1; })()"); await sleep(1500); }
  { const sol = await ev('solve(window.slipkins.G.L.g, window.slipkins.G.L.cr).sol'); const m = JSON.parse(await ev(motionProbe(KEYS[sol[0]]))); say('motion with animations on: ' + JSON.stringify(m)); ok(!m.err && m.slideFrames >= glideFrames(m), `a slide glides over its full length with animations on (${m.slideFrames} frames over ${m.slideMs} of ${m.plannedMs} ms at ${m.fps} fps)`); }

  // v3.14: the app bridge, Firebase events in the debug log, Google test ads and the daily reminder
  ok(await ev("!!window.SlipkinsNative && document.documentElement.classList.contains('native')"), 'the game finds the app (window.SlipkinsNative)');
  await ev("(() => { closePanel(); G = null; save.coins = 5000; persist(); show('closet'); return 1; })()"); await sleep(1200);
  await ev("(() => { const b = [...document.querySelectorAll('#closetBody [data-h]')].find(b => { const h = HATS.find(x => x.id === b.dataset.h); return h && h.price; }); b.click(); return 1; })()"); await sleep(600);
  await ev("document.getElementById('tBuy').click(), 1"); await sleep(800);
  await ev("(() => { closetTab = 'trails'; buildCloset(); const b = [...document.querySelectorAll('#closetBody [data-t]')].find(b => !trailOwned(b.dataset.t)); b && b.click(); return 1; })()"); await sleep(600);
  await ev("(() => { const b = document.getElementById('tBuy'); b && b.click(); return 1; })()"); await sleep(1500);
  shot('7-closet');
  const evs = events();
  say('events in the debug log: ' + [...new Set(evs.map(e => e.name))].join(', '));
  for (const n of ['level_start', 'level_win', 'tutorial_begin', 'tutorial_step', 'tutorial_complete', 'earn_virtual_currency', 'spend_virtual_currency']) ok(evs.some(e => e.name === n), n + ' reaches the debug log' + (evs.find(e => e.name === n) ? ': ' + evs.find(e => e.name === n).p.slice(0, 140) : ''));
  ok(evs.filter(e => e.name === 'level_win').length >= 6, 'a level_win for each level played (' + evs.filter(e => e.name === 'level_win').length + ')');
  ok(hasEvent('level_win', /stars=\d/) && hasEvent('level_win', /moves=\d/), 'level_win carries stars and moves');
  ok(hasEvent('tutorial_step', /name=lesson_1_done/) && hasEvent('tutorial_step', /name=shop_unlocked/), 'tutorial_step for the first lesson and for the Shop opening');
  ok(hasEvent('earn_virtual_currency', /source=level_win/) && hasEvent('earn_virtual_currency', /balance=\d/), 'coins earned carry the source and the balance after');
  ok(hasEvent('cosmetic_buy', /kind=hat/) && hasEvent('spend_virtual_currency', /item_name=hat_/), 'buying a hat logs cosmetic_buy and coins spent');
  ok(hasEvent('cosmetic_buy', /kind=trail/), 'buying a trail logs cosmetic_buy');

  // banner: the game's strip on the map gets a real Google test banner in the app
  await ev("(() => { save.fast = true; persist(); closePanel(); show('map'); return 1; })()");
  let banLog = [];
  for (let t = 0; t < 25 && !banLog.some(l => /banner (loaded|failed)/.test(l)); t++) { await sleep(1000); banLog = tagLog('SlipkinsAds'); }
  const banLine = banLog.filter(l => /banner/.test(l)).map(l => l.replace(/^.*SlipkinsAds: /, '')).join(' | ');
  say('banner: ' + (banLine || 'nothing logged'));
  ok(/banner (loaded|failed)/.test(banLine), 'the map asks for a test banner and it loads or fails without trouble: ' + banLine);
  shot('7b-map-banner');
  await ev("(() => { show('title'); return 1; })()"); await sleep(1000);

  // rewarded and interstitial test ads: shown full screen, closed, and the game hears back exactly once
  for (const [kind, label] of [['rv', 'ci test reward'], ['inter', 'between levels']]) {
    const a = await fullscreenAd(ev, kind, label);
    say(`${kind === 'rv' ? 'rewarded' : 'interstitial'} ad: ${a.sawAd ? 'shown' : 'not shown'}, game told ${a.r}; ${a.log}${a.top ? '; top ' + a.top : ''}`);
    ok(a.r !== 'none', `${kind === 'rv' ? 'rewarded' : 'interstitial'} test ad: the game hears back after it is ${a.sawAd ? 'shown and closed' : 'unavailable'} (${a.r})`);
    ok(adb('shell', 'pidof', APP).trim() !== '', 'app still running after the ' + (kind === 'rv' ? 'rewarded' : 'interstitial') + ' ad');
    await ev("(() => { closePanel(); return 1; })()"); await sleep(800);
  }
  say('ad events: ' + events().filter(e => /^ad_/.test(e.name)).map(e => e.name + ' ' + e.p).join(' | '));

  // daily reminder: the game asks once the Daily Glide was played; Android's permission is granted here as a tester would
  try { adb('shell', 'pm', 'grant', APP, 'android.permission.POST_NOTIFICATIONS'); } catch (e) { say('grant failed: ' + e.message.slice(0, 120)); }
  await ev("(() => { closePanel(); G = null; save.glide.last = today(); persist(); show('daily'); return 1; })()"); await sleep(2200);
  const asked = await ev("!!document.getElementById('nYes')");
  ok(asked, 'the reminder question shows after the Daily Glide was played');
  shot('10-reminder-ask');
  if (asked) { await ev("document.getElementById('nYes').click(), 1"); await sleep(2000); }
  ok(await ev('window.SlipkinsNative.remindState()') === 'on', 'the daily reminder is on: ' + await ev('window.SlipkinsNative.remindState()'));
  ok(hasEvent('reminder_on'), 'reminder_on reaches the debug log');
  ok(/com\.neurodicted\.slipkins/.test(adb('shell', 'dumpsys', 'alarm')), 'the daily reminder alarm is scheduled');
  ok(await ev('window.SlipkinsNative.debugReminder()'), 'the reminder notification can be posted');
  await sleep(1500);
  const notif = adb('shell', 'dumpsys', 'notification', '--noredact');
  ok(/pkg=com\.neurodicted\.slipkins/.test(notif) && /Daily Glide|streak/.test(notif), 'the reminder shows in the notification shade');
  adb('shell', 'cmd', 'statusbar', 'expand-notifications'); await sleep(1500); shot('11-notification'); adb('shell', 'cmd', 'statusbar', 'collapse'); await sleep(800);
  const push = tagLog('SlipkinsPush').map(l => l.replace(/^.*SlipkinsPush: /, '').replace(/(token ready: ).{12}.*/, '$1(token)'));
  say('push: ' + (push.join(' | ') || 'nothing logged'));
  say('remote config: ' + (tagLog('SlipkinsApp').map(l => l.replace(/^.*SlipkinsApp: /, '')).join(' | ') || 'nothing logged'));

  const lc = adb('logcat', '-d');
  const crash = lc.split('\n').filter(l => /FATAL EXCEPTION|AndroidRuntime: .*Exception/.test(l));
  const jsErr = lc.split('\n').filter(l => /chromium.*Uncaught|Console.*Uncaught/.test(l));
  ok(!crash.length, 'no crash in the log' + (crash.length ? ': ' + crash.slice(0, 3).join(' | ') : ''));
  ok(!jsErr.length, 'no page errors in the log' + (jsErr.length ? ': ' + jsErr.slice(0, 3).join(' | ') : ''));
  fs.writeFileSync(`${OUT}/logcat.txt`, lc);
  ws.close(); done();
})().catch(e => { ok(false, 'check stopped: ' + e.message); try { shot('error'); } catch (x) {} done(); });
