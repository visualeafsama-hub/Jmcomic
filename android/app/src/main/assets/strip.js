"use strict";

// 所有页保留顺序和占位高度，只有视窗附近的页持有解码后的图片或画布。
class ChapterStrip {
  constructor(viewport, container, count, load, onPosition) {
    this.viewport = viewport;
    this.container = container;
    this.load = load;
    this.onPosition = onPosition;
    this.visible = new Set();
    this.inFlight = 0;
    this.active = true;
    this.frame = 0;
    this.slots = [];
    const fragment = document.createDocumentFragment();
    for (let i = 0; i < count; i++) {
      const node = document.createElement("div");
      node.className = "stripPage";
      node.dataset.index = i;
      this.slots.push({node, index:i, state:"idle"});
      fragment.appendChild(node);
    }
    container.replaceChildren(fragment);
    viewport.scrollTop = 0;
    this.observer = new IntersectionObserver(entries => {
      if (!this.active) return;
      for (const entry of entries) {
        const slot = this.slots[Number(entry.target.dataset.index)];
        if (entry.isIntersecting) this.visible.add(slot);
        else {
          this.visible.delete(slot);
          if (slot.state === "ready") this.release(slot);
        }
      }
      this.pump();
    }, {root:viewport, rootMargin:"80% 0px"});
    this.slots.forEach(s => this.observer.observe(s.node));
    this.onScroll = () => {
      if (!this.frame) this.frame = requestAnimationFrame(() => {
        this.frame = 0;
        this.updatePosition();
      });
    };
    viewport.addEventListener("scroll", this.onScroll, {passive:true});
    window.addEventListener("resize", this.onScroll);
    this.updatePosition();
  }

  updatePosition() {
    if (!this.active) return;
    // 屏首只剩上一页的一小条时，页码应跟随正在阅读的下一页。
    const bounds = this.viewport.getBoundingClientRect();
    const top = bounds.top + Math.min(120, bounds.height / 3);
    let lo = 0, hi = this.slots.length - 1;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (this.slots[mid].node.getBoundingClientRect().bottom > top) hi = mid;
      else lo = mid + 1;
    }
    // 最后一页可能比一屏短，滚到底时也应能到达最后一个页码。
    const atEnd = this.viewport.scrollTop > 0 && this.viewport.scrollHeight -
      this.viewport.clientHeight - this.viewport.scrollTop < 2;
    this.position = this.viewport.scrollTop <= 1 ? 0 : atEnd ? this.slots.length - 1 : lo;
    this.onPosition(this.position);
  }

  jump(index) {
    if (!this.slots[index]) return;
    const delta = this.slots[index].node.getBoundingClientRect().top - this.viewport.getBoundingClientRect().top;
    this.viewport.scrollTop += Math.ceil(delta);
    this.updatePosition();
  }

  pump() {
    if (!this.active) return;
    const nearby = [...this.visible].filter(s => s.state === "idle")
      .sort((a,b) => Math.abs(a.index - this.position) - Math.abs(b.index - this.position));
    for (const slot of nearby) {
      if (this.inFlight >= 2) break;
      this.render(slot);
    }
  }

  async render(slot) {
    slot.state = "loading";
    this.inFlight++;
    const label = document.createElement("span");
    label.className = "pageLabel"; label.textContent = "正在打开第 " + (slot.index + 1) + " 页…";
    slot.node.replaceChildren(label);
    try {
      const result = await this.load(slot.index, () => this.active && this.visible.has(slot));
      if (!result || !this.active || !this.visible.has(slot)) { this.release(slot); return; }
      slot.node.style.aspectRatio = result.width + " / " + result.height;
      slot.node.replaceChildren(result.element);
      slot.state = "ready";
      this.onScroll();
    } catch (e) {
      if (!this.active || !this.visible.has(slot)) { this.release(slot); return; }
      slot.state = "error";
      label.textContent = "第 " + (slot.index + 1) + " 页 · " + e.message;
      const retry = document.createElement("button");
      retry.textContent = "重试本页";
      retry.onclick = () => { slot.state = "idle"; this.pump(); };
      slot.node.appendChild(retry);
    } finally { this.inFlight--; this.pump(); }
  }

  release(slot) {
    const canvas = slot.node.querySelector("canvas");
    if (canvas) { canvas.width = 0; canvas.height = 0; }
    slot.node.replaceChildren();
    slot.state = "idle";
  }

  dispose() {
    this.active = false;
    this.observer.disconnect();
    cancelAnimationFrame(this.frame);
    this.viewport.removeEventListener("scroll", this.onScroll);
    window.removeEventListener("resize", this.onScroll);
    this.visible.clear();
    this.slots.forEach(s => this.release(s));
    this.container.replaceChildren();
  }
}
