// Stage 3's browser half: open an invitation page in headless Chromium, screenshot it, print what it shows as JSON.
//   node stage3_page.js <url> <screenshot.png>
const { chromium } = require("playwright");
(async () => {
  const [url, shot] = process.argv.slice(2);
  const browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 1100, height: 1400 } });
  const failed = [];
  page.on("requestfailed", (r) => failed.push(r.url()));
  page.on("response", (r) => { if (r.status() >= 400) failed.push(`${r.status()} ${r.url()}`); });
  await page.goto(url, { waitUntil: "load" });
  await page.waitForTimeout(1500);
  const out = await page.evaluate(() => {
    const t = (sel) => Array.from(document.querySelectorAll(sel)).map((e) => e.textContent.trim());
    const ok = document.querySelector(".invite-ok");
    const bad = document.querySelector(".invite-bad");
    const face = document.querySelector("img.invite-face");
    return {
      title: document.title, ok_shown: ok && !ok.hidden, bad_shown: bad && !bad.hidden,
      name: t('[data-f="name"]')[0], mc: t('[data-f="mc"]')[0], neo: t('[data-f="neo"]')[0],
      moddy: t('[data-f="moddy"]')[0], why: t('[data-f="why"]')[0],
      commands: Array.from(document.querySelectorAll(".install-cmd")).map((e) => ({
        label: (e.getAttribute("data-os") || e.closest("[data-os]")?.getAttribute("data-os") || ""),
        text: (e.querySelector("code") || e).textContent.trim() })),
      face_src: face && face.currentSrc, face_ok: face && face.complete && face.naturalWidth > 0,
    };
  });
  out.failed_requests = failed;
  await page.screenshot({ path: shot, fullPage: true });
  await browser.close();
  console.log(JSON.stringify(out));
})().catch((e) => { console.error(e); process.exit(1); });
