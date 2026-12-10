"use strict";
const $ = id => document.getElementById(id);
const pending = new Map();
const inflightPages = new Map();
const cacheRows = new Map();
let caching = null;
let serial = 0, revision = 0, session = "", book = null, chapter = null, position = 0;
let closing = false;
let strip = null, favorites = new Map(), coverReady = false, favoriteBusy = false;

// 每条后台消息关联自己的请求。离开作品后丢弃迟到的响应。
window.inkReply = (id, value, error) => {
  const task = pending.get(id);
  if (!task) return;
  pending.delete(id);
  if (error) task.reject(new Error(error));
  else task.resolve(value);
};
function call(action, id = "", index = 0) {
  return new Promise((resolve, reject) => {
    const n = ++serial;
    pending.set(n, {resolve, reject});
    if (action.startsWith("shelf.")) Ink.favorites(n, action.slice(6), session);
    else if (action === "close") Ink.close(n, session);
    else Ink.request(n, session, action, id, index);
  });
}
function renderShelf(items) {
  favorites = new Map(items.map(item => [item.id, item]));
  $("shelf").hidden = !items.length;
  $("shelfButton").hidden = $("home").hidden || !items.length;
  $("shelfCount").textContent = items.length + " 部";
  const cards = document.createDocumentFragment();
  for (const item of items) {
    const button = document.createElement("button");
    const cover = document.createElement("img"), title = document.createElement("span");
    const id = document.createElement("small"), arrow = document.createElement("b");
    button.className = "shelfItem"; cover.alt = ""; cover.loading = "lazy";
    cover.src = "/favorites/" + item.id;
    title.className = "shelfName"; title.textContent = item.name;
    id.textContent = "JM " + item.id; title.append(id); arrow.textContent = "→";
    button.append(cover, title, arrow); button.onclick = () => openWork(item.id, item);
    cards.append(button);
  }
  $("shelfList").replaceChildren(cards);
  favoriteButton();
}
async function refreshShelf() {
  try { renderShelf(await call("shelf.list")); }
  catch (e) { if (!closing) $("searchStatus").textContent = e.message; }
}
$("shelfButton").onclick = () => $("shelf").scrollIntoView({block:"start"});
function favoriteButton() {
  const saved = !!book && favorites.has(book.id);
  $("favorite").setAttribute("aria-pressed", String(saved));
  $("favorite").textContent = saved ? "★ 已收藏" : "☆ 收藏";
  $("favorite").disabled = !book || favoriteBusy || (!saved && !coverReady);
}
$("favorite").onclick = async () => {
  if (!book || favoriteBusy) return;
  const owner = session;
  favoriteBusy = true; favoriteButton();
  try {
    const items = await call(favorites.has(book.id) ? "shelf.remove" : "shelf.save");
    renderShelf(items);
  } catch (e) { if (session === owner && !closing) $("albumStatus").textContent = e.message; }
  finally { if (session === owner) { favoriteBusy = false; favoriteButton(); } }
};
function resetStrip() {
  if (strip) strip.dispose();
  strip = null; $("nextChapter").hidden = true; $("nextChapter").onclick = null;
}
function screen(name) {
  $("home").hidden = name !== "home";
  $("album").hidden = name !== "album";
  $("shell").hidden = name === "reader";
  $("shelfButton").hidden = name !== "home" || !favorites.size;
  $("reader").hidden = name !== "reader";
  $("help").hidden = true;
  $("helpButton").setAttribute("aria-expanded", "false");
  document.body.classList.toggle("dark", name === "reader");
  Ink.theme(name === "reader");
  window.scrollTo(0, 0);
}
function homeIdle() {
  $("workId").disabled = false;
  $("searchButton").disabled = false;
  $("cancelSearch").hidden = true;
}
window.closeWork = async function (notice = "") {
  if (!session || closing) return;
  closing = true;
  ++revision;
  resetStrip();
  for (const task of pending.values()) task.reject(new Error("作品已关闭"));
  pending.clear();
  inflightPages.clear();
  cacheRows.clear();
  caching = null;
  $("page").replaceChildren(); $("retryPage").onclick = null;
  try {
    await call("close");
    session = ""; book = null; chapter = null; position = 0; favoriteBusy = false; coverReady = false;
    $("cover").removeAttribute("src"); $("cover").hidden = true;
    $("title").textContent = ""; $("author").textContent = ""; $("albumId").textContent = "";
    $("chapters").replaceChildren(); $("chapterTitle").textContent = "";
    $("albumStatus").textContent = ""; $("searchStatus").textContent = notice || "本次阅读缓存已清除";
    if (!notice) $("workId").value = "";
    homeIdle(); screen("home"); await refreshShelf();
  } catch (e) {
    const status = $("reader").hidden ? ($("album").hidden ? "searchStatus" : "albumStatus") : "pageNotice";
    $(status).textContent = e.message + "，请再次关闭作品";
  } finally { closing = false; }
};
document.querySelectorAll(".close").forEach(button => button.onclick = () => window.closeWork());
$("cancelSearch").onclick = () => window.closeWork();
$("helpButton").onclick = () => {
  $("help").hidden = !$("help").hidden;
  $("helpButton").setAttribute("aria-expanded", String(!$("help").hidden));
};
$("search").onsubmit = event => {
  event.preventDefault();
  if (session) return;
  const match = /^(?:JM\s*)?([1-9][0-9]{0,11})$/i.exec($("workId").value.trim());
  if (!match) { $("searchStatus").textContent = "请输入有效的作品编号"; $("workId").focus(); return; }
  openWork(match[1], favorites.get(match[1]));
};
function openWork(id, saved) {
  if (session || closing) return;
  ++revision;
  session = Ink.open(id);
  if (!session) { $("searchStatus").textContent = "无法打开临时阅读目录"; return; }
  $("workId").blur(); $("workId").disabled = true; $("searchButton").disabled = true;
  $("cancelSearch").hidden = false; $("searchStatus").textContent = "正在查找作品…";
  $("albumStatus").textContent = ""; $("retryAlbum").hidden = true;
  $("coverStatus").textContent = "正在加载封面…"; $("coverStatus").hidden = false;
  $("retryCover").hidden = true; $("cover").hidden = true;
  if (saved) {
    book = saved;
    $("albumId").textContent = "JM " + saved.id; $("title").textContent = saved.name;
    $("author").textContent = ""; $("chapterTotal").textContent = "正在获取…";
    $("cover").src = "/favorites/" + saved.id; $("cover").hidden = false; $("coverStatus").hidden = true;
    favoriteButton(); screen("album");
  }
  loadAlbum(saved);
}
async function loadCover() {
  const owner = session;
  $("retryCover").hidden = true;
  try {
    const result = await call("cover");
    const cover = await loadImage(result.url);
    if (owner !== session || closing) return;
    $("cover").src = cover.src; $("cover").hidden = false; $("coverStatus").hidden = true;
    coverReady = true; favoriteButton();
  } catch (e) {
    if (owner !== session || closing) return;
    $("coverStatus").textContent = e.message; $("coverStatus").hidden = false; $("retryCover").hidden = false;
  }
}
$("retryCover").onclick = loadCover;
async function loadAlbum(saved) {
  const owner = session;
  $("retryAlbum").hidden = true;
  try {
    const result = await call("album");
    if (owner !== session || closing) return;
    book = result;
    $("title").textContent = book.name; $("author").textContent = book.author;
    $("albumId").textContent = "JM " + book.id;
    $("albumStatus").textContent = "";
    favoriteButton(); loadCover();
    $("chapterTotal").textContent = book.chapters.length + " 章";
    $("chapters").replaceChildren();
    book.chapters.forEach((ch, i) => {
      const button = document.createElement("button");
      button.className = "chapter";
      const number = document.createElement("small"), title = document.createElement("span"), arrow = document.createElement("b");
      number.textContent = String(i + 1).padStart(2, "0"); title.textContent = ch.name || "第 " + (i + 1) + " 话"; arrow.textContent = "→";
      button.append(number, title, arrow); button.onclick = () => openChapter(ch);
      const row = document.createElement("div"), cache = document.createElement("button");
      row.className = "chapterRow"; cache.className = "cacheButton";
      cache.textContent = "缓存本章"; cache.onclick = () => cacheChapter(ch);
      cacheRows.set(ch.id, {button:cache, pages:new Set(), total:0});
      row.append(button, cache); $("chapters").appendChild(row);
    });
    screen("album");
  } catch (e) {
    if (owner !== session || closing) return;
    if (!saved) { await window.closeWork(e.message); return; }
    $("chapterTotal").textContent = "";
    $("albumStatus").textContent = e.message;
    $("retryAlbum").hidden = false; $("retryAlbum").onclick = () => loadAlbum(saved);
  }
}
function refreshCache(id) {
  const row = cacheRows.get(id);
  if (!row) return;
  if (row.total && row.pages.size === row.total) row.button.textContent = "打开缓存";
  else if (caching === id) row.button.textContent = row.total ? row.pages.size + " / " + row.total : "准备中…";
  else row.button.textContent = row.pages.size ? "继续缓存" : "缓存本章";
  row.button.disabled = !!caching && (caching === id || row.pages.size !== row.total || !row.total);
}
async function cacheChapter(ch) {
  const row = cacheRows.get(ch.id);
  if (row.total && row.pages.size === row.total) { openChapter(ch); return; }
  if (caching || closing) return;
  const owner = session;
  caching = ch.id; cacheRows.forEach((_, id) => refreshCache(id));
  $("albumStatus").textContent = "";
  try {
    const data = await call("chapter", ch.id);
    row.total = data.files.length;
    for (let i = 0; i < row.total; i++) {
      if (closing || session !== owner) return;
      await prepare(data, i);
    }
  } catch (e) {
    if (session === owner && !closing) $("albumStatus").textContent = e.message;
  } finally {
    if (session === owner) { caching = null; cacheRows.forEach((_, id) => refreshCache(id)); }
  }
}
async function openChapter(ch) {
  const turn = ++revision;
  resetStrip();
  chapter = null; position = 0;
  $("page").replaceChildren(); $("pageNotice").textContent = "正在打开章节…";
  $("chapterTitle").textContent = ch.name || "阅读"; $("counter").textContent = "";
  $("prev").disabled = $("next").disabled = true; $("retryPage").hidden = true;
  screen("reader");
  try {
    const data = await call("chapter", ch.id);
    if (turn !== revision) return;
    chapter = data; $("chapterTitle").textContent = data.name;
    $("pageNotice").textContent = "";
    strip = new ChapterStrip($("viewport"), $("page"), data.files.length, async (index, needed) => {
      const page = await prepare(data, index);
      if (!needed()) return null;
      const image = await loadImage(page.url);
      if (!needed()) return null;
      return {width:image.naturalWidth, height:image.naturalHeight, element:pageElement(image, data.slices[index])};
    }, index => {
      position = index;
      $("prev").disabled = index === 0; $("next").disabled = index === data.files.length - 1;
      $("counter").textContent = (index + 1) + " / " + data.files.length;
    });
    const next = book.chapters[book.chapters.findIndex(entry => entry.id === ch.id) + 1];
    if (next) { $("nextChapter").hidden = false; $("nextChapter").onclick = () => openChapter(next); }
  } catch (e) {
    if (turn === revision) showError(e.message, () => openChapter(ch));
  }
}
function showError(message, retry) {
  $("pageNotice").textContent = message;
  $("retryPage").hidden = false; $("retryPage").onclick = retry;
}
function prepare(ch, index) {
  const key = session + "/" + ch.id + "/" + index;
  if (inflightPages.has(key)) return inflightPages.get(key);
  const task = call("page", ch.id, index).then(page => {
    const row = cacheRows.get(ch.id);
    if (row) { row.total = ch.files.length; row.pages.add(index); refreshCache(ch.id); }
    return page;
  }).finally(() => inflightPages.delete(key));
  inflightPages.set(key, task);
  return task;
}
function loadImage(url) {
  return new Promise((resolve, reject) => {
    const image = new Image();
    image.alt = "漫画内页";
    image.onload = () => resolve(image);
    image.onerror = () => reject(new Error("缓存页无法打开，请重试"));
    image.src = url;
  });
}
// 按仓库的图片分条规则恢复像素行；未分条的图片保留原格式与 GIF 动画。
function pageElement(image, bands) {
  if (bands === 0) return image;
  const w = image.naturalWidth, h = image.naturalHeight;
  const canvas = document.createElement("canvas");
  canvas.width = w; canvas.height = h; canvas.setAttribute("aria-label", "漫画内页");
  const ctx = canvas.getContext("2d");
  const step = Math.floor(h / bands), extra = h % bands;
  for (let i = 0; i < bands; i++) {
    const size = step + (i === 0 ? extra : 0);
    if (!size) continue;
    const src = h - step * (i + 1) - extra, dst = step * i + (i === 0 ? 0 : extra);
    ctx.drawImage(image, 0, src, w, size, 0, dst, w, size);
  }
  return canvas;
}
$("contents").onclick = () => {
  ++revision; chapter = null; resetStrip(); screen("album");
};
$("prev").onclick = () => strip && strip.jump(position - 1);
$("next").onclick = () => strip && strip.jump(position + 1);
refreshShelf();
