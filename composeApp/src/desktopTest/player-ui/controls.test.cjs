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

async function player(t, options) {
  const page = await browser.newPage(options);
  t.after(() => page.close());
  page.setDefaultTimeout(3000);
  await page.clock.install();
  await page.addInitScript(() => {
    window.events = [];
    window.chrome ??= {};
    window.chrome.webview = { postMessage: message => window.events.push(message) };
  });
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

test("speed panel lists speeds above 2x and applies them", async t => {
  const page = await player(t);
  await page.click('[data-command="speed"]');
  await page.clock.runFor(300);
  assert.equal(await page.locator("#speedModal").isVisible(), true);
  const labels = await page.locator("#speedOptionList .track-label").allTextContents();
  assert.deepEqual(labels.slice(-3), ["2.5x", "3x", "4x"]);
  await page.locator("#speedOptionList .track-row").last().click();
  assert.deepEqual(await page.evaluate(() => window.events.splice(0)
    .filter(event => event.type === "setPlaybackSpeed")
    .map(event => [event.type, event.value])), [["setPlaybackSpeed", 4]]);
});

test("custom speed slider sends speeds above 2x and updates its label", async t => {
  const page = await player(t);
  await page.click('[data-command="speed"]');
  await page.clock.runFor(300);
  await page.focus("#speedSlider");
  assert.equal(await page.locator("#speedCustomValue").textContent(), "1x");
  await page.keyboard.press("End");
  assert.equal(await page.locator("#speedCustomValue").textContent(), "4x");
  await page.keyboard.press("ArrowLeft");
  await page.keyboard.press("ArrowLeft");
  assert.equal(await page.locator("#speedCustomValue").textContent(), "3.9x");
  assert.deepEqual(await page.evaluate(() => window.events.splice(0)
    .filter(event => event.type === "setPlaybackSpeed")
    .map(event => [event.type, event.value])), [
      ["setPlaybackSpeed", 4],
      ["setPlaybackSpeed", 3.95],
      ["setPlaybackSpeed", 3.9],
    ]);
  await page.keyboard.press("Escape");
  await page.focus("#playerRoot");
  await page.keyboard.press("Shift+Period");
  assert.deepEqual(await page.evaluate(() => window.events.splice(0)
    .filter(event => event.type === "setPlaybackSpeed")
    .map(event => [event.type, event.value])), [["setPlaybackSpeed", 4]]);
});
