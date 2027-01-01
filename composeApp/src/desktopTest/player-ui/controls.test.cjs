const { after, before, test } = require("node:test");
const assert = require("node:assert/strict");
const { pathToFileURL } = require("node:url");
const { resolve } = require("node:path");
const playwright = require("playwright-core");

const controls = pathToFileURL(resolve(__dirname, "../../desktopMain/resources/player-ui/controls.html")).href;
let browser;

before(async () => {
  browser = await playwright[process.env.PLAYER_BROWSER || "chromium"].launch({
    executablePath: process.env.PLAYER_EXECUTABLE,
  });
});

after(() => browser?.close());

async function player(t, options, { linux = false } = {}) {
  const page = await browser.newPage(options);
  t.after(() => page.close());
  page.setDefaultTimeout(3000);
  await page.clock.install();
  await page.addInitScript(linux => {
    window.events = [];
    const bridge = { postMessage: message => window.events.push(message) };
    if (linux) {
      // The Linux bridge snapshots the page and registers overlayDirty for it.
      window.dirty = [];
      window.webkit = { messageHandlers: { player: bridge, overlayDirty: { postMessage: value => window.dirty.push(value) } } };
    } else {
      window.chrome ??= {};
      window.chrome.webview = bridge;
    }
  }, linux);
  await page.goto(controls);
  await page.evaluate(() => {
    window.playerControls({ controlsVisible: true, holdToSpeedEnabled: true });
    window.playerUpdate({ duration: 100, position: 30, paused: false, volumeLevel: 0.5 });
    window.events.length = 0;
  });
  return page;
}

const hidden = page => page.locator("#playerRoot").evaluate(el => el.classList.contains("chrome-hidden"));
const commands = page => page.evaluate(() => window.events.splice(0).map(e => e.type)
  .filter(type => type !== "keepChromeVisible" && type !== "cursorActivity"));

test("the wheel adjusts volume off the timeline and seeks over it or with shift", async t => {
  const page = await player(t);
  for (const selector of ["#volumeSlider", "#volumeButton", "#playerRoot"]) {
    await page.dispatchEvent(selector, "wheel", { deltaY: 100 });
    assert.deepEqual(await commands(page), ["volumeChange"]);
  }
  await page.dispatchEvent("#seek", "wheel", { deltaY: 100 });
  await page.dispatchEvent("#playerRoot", "wheel", { deltaY: 100, shiftKey: true });
  assert.deepEqual(await commands(page), ["scrubFinish", "scrubFinish"]);
  await page.dispatchEvent("#playerRoot", "wheel", { deltaX: 4, deltaY: 0.5 });
  await page.dispatchEvent("#playerRoot", "wheel", { deltaY: 3, ctrlKey: true });
  assert.deepEqual(await commands(page), []);
});

test("motion reveals idle controls immediately and restarts the timer over video", async t => {
  const page = await player(t);
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
  await page.mouse.move(600, 320);
  assert.equal(await hidden(page), false);
  await page.clock.runFor(3000);
  await page.mouse.move(650, 330);
  await page.clock.runFor(900);
  assert.equal(await hidden(page), false);
  await page.clock.runFor(2800);
  assert.equal(await hidden(page), true);
});

test("pointer hover holds controls until the pointer leaves the button", async t => {
  const page = await player(t);
  await page.click("#volumeButton");
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), false);
  await page.mouse.move(500, 300);
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
});

test("controls hide while the pointer rests on an empty part of the bottom bar", async t => {
  const page = await player(t);
  const box = selector => page.locator(selector).boundingBox();
  const pill = await box(".action-pill");
  const volume = await box("#volumeControl");
  await page.mouse.move((pill.x + pill.width + volume.x) / 2, pill.y + pill.height / 2);
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
});

test("a trembling mouse does not keep the controls on screen but a slow move does", async t => {
  const page = await player(t);
  await page.mouse.move(600, 320);
  for (let i = 0; i < 10; i++) {
    await page.clock.runFor(500);
    await page.mouse.move(600 + (i % 2), 320);
  }
  assert.equal(await hidden(page), true);
  await page.mouse.move(650, 320);
  assert.equal(await hidden(page), false);
  for (let i = 1; i <= 10; i++) {
    await page.clock.runFor(500);
    await page.mouse.move(650 + i, 320);
  }
  assert.equal(await hidden(page), false);
});

test("arrow keys adjust a focused volume slider without seeking", async t => {
  const page = await player(t);
  await page.focus("#volumeSlider");
  await page.keyboard.press("ArrowRight");
  assert.deepEqual(await commands(page), ["volumeChange"]);
  await page.focus("#playerRoot");
  await page.keyboard.press("ArrowRight");
  assert.deepEqual(await commands(page), ["keyboardSeekForward"]);
});

test("external player handoff is available only on supported streams", async t => {
  const page = await player(t);
  const external = page.locator("#externalPlayerButton");
  assert.equal(await external.isVisible(), false);
  await page.evaluate(() => window.playerControls({ showExternalPlayer: true, externalPlayerLabel: "Open in VLC" }));
  assert.equal(await external.getAttribute("aria-label"), "Open in VLC");
  assert.equal(await external.getAttribute("title"), "Open in VLC");
  await external.click();
  assert.deepEqual(await commands(page), ["external"]);
  await page.evaluate(() => window.playerControls({ showExternalPlayer: false }));
  assert.equal(await external.isVisible(), false);
});

test("space activates a focused button and only toggles playback on the video", async t => {
  const page = await player(t);
  await page.focus("#volumeButton");
  await page.keyboard.press("Space");
  assert.deepEqual(await commands(page), ["volumeChangeTemporary"]);
  await page.focus("#playerRoot");
  await page.keyboard.press("Space");
  assert.deepEqual(await commands(page), ["setPlaybackStateQuiet"]);
});

test("the first touch reveals hidden controls without pausing playback", async t => {
  const page = await player(t, { hasTouch: true });
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
  await commands(page);
  await page.touchscreen.tap(540, 300);
  await page.clock.runFor(300);
  assert.equal(await hidden(page), false);
  assert.deepEqual(await commands(page), []);
  await page.touchscreen.tap(700, 300);
  await page.clock.runFor(300);
  assert.deepEqual(await commands(page), ["setPlaybackStateQuiet"]);
});

test("Tab reveals video controls and holds them while keyboard focus is inside", async t => {
  const page = await player(t);
  await page.clock.runFor(3600);
  await page.keyboard.press("Tab");
  assert.equal(await hidden(page), false);
  await page.focus("#volumeSlider");
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), false);
  await page.focus("#playerRoot");
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
});

test("Space restores the original speed on release or focus loss", async t => {
  const page = await player(t);
  for (const blur of [false, true]) {
    await page.keyboard.down("Space");
    await page.clock.runFor(300);
    if (blur) await page.evaluate(() => window.dispatchEvent(new Event("blur")));
    await page.keyboard.up("Space");
    assert.deepEqual(await page.evaluate(() => window.events.splice(0)
      .filter(event => event.type === "setPlaybackSpeed" || event.type === "setPlaybackStateQuiet")
      .map(event => [event.type, event.value])), [["setPlaybackSpeed", 2], ["setPlaybackSpeed", 1]]);
  }
});

test("the wheel leaves scrolling inside player menus alone", async t => {
  const page = await player(t);
  await page.keyboard.press("a");
  await commands(page);
  await page.dispatchEvent("#audioTrackList", "wheel", { deltaY: 100 });
  assert.deepEqual(await commands(page), []);
});

test("Linux keeps the hidden timeline still and catches up when the controls return", async t => {
  const page = await player(t, undefined, { linux: true });
  const time = () => page.locator("#timeLabel").textContent();
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
  await page.evaluate(() => window.playerUpdate({ duration: 100, position: 42, bufferedPosition: 60, paused: false, volumeLevel: 0.5 }));
  assert.equal(await time(), "00:30 / 01:40");
  await page.mouse.move(600, 320);
  assert.equal(await hidden(page), false);
  assert.equal(await time(), "00:42 / 01:40");
  assert.equal(await page.locator("#seek").evaluate(el => el.style.getPropertyValue("--bufferProgress")), "60%");
});

test("Linux still renders a hidden play-state change at once", async t => {
  const page = await player(t, undefined, { linux: true });
  await page.clock.runFor(3600);
  await page.evaluate(() => window.playerUpdate({ duration: 100, position: 42, paused: true, volumeLevel: 0.5 }));
  assert.equal(await page.locator("#timeLabel").textContent(), "00:42 / 01:40");
});

test("other platforms keep updating the hidden timeline", async t => {
  const page = await player(t);
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
  await page.evaluate(() => window.playerUpdate({ duration: 100, position: 42, paused: false, volumeLevel: 0.5 }));
  assert.equal(await page.locator("#timeLabel").textContent(), "00:42 / 01:40");
});

test("Linux dirty reports say whether an animation or spinner is still running", async t => {
  const page = await player(t, undefined, { linux: true });
  // Ends whatever the first render started, so only the steps below animate.
  const settle = () => page.evaluate(() => {
    document.getAnimations().forEach(animation => animation.finish());
    window.dirty.length = 0;
  });
  const update = position => page.evaluate(position => window.playerUpdate({
    duration: 100, position, paused: false, volumeLevel: 0.5, loading: position > 60,
  }), position);
  // The bridge acts on the latest report.
  const lastReport = async () => {
    await page.clock.runFor(1);
    return page.evaluate(() => window.dirty.splice(0).at(-1));
  };
  await page.clock.runFor(1);
  await settle();
  await update(42);
  assert.equal(await lastReport(), 1);
  await page.evaluate(() => {
    window.fade = document.getElementById("timeLabel").animate([{ opacity: 1 }, { opacity: 0.5 }], 60000);
  });
  await update(43);
  assert.equal(await lastReport(), 0);
  await page.evaluate(() => window.fade.cancel());
  await settle();
  await update(44);
  assert.equal(await lastReport(), 1);
  // The buffering spinner is a canvas drawn every frame, which no animation list shows.
  await update(70);
  await page.clock.runFor(1);
  await settle();
  await update(71);
  assert.equal(await lastReport(), 0);
});
