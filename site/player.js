const player = document.querySelector("[data-player]");
const timeline = player.querySelector(".timeline");
const timeLabel = player.querySelector("[data-time]");
const playButton = player.querySelector('[data-action="play"]');
const duration = Number(timeline.max);
const lines = [...player.querySelectorAll(".lyric-line")].map((button) => {
  const text = button.textContent.trim();
  const readings = button.dataset.reading.split(" ");
  const glyphs = Array.from(text, (character, index) => {
    const ruby = document.createElement("ruby");
    const glyph = document.createElement("span");
    const reading = document.createElement("rt");
    ruby.className = "lyric-character";
    glyph.textContent = character;
    reading.textContent = readings[index];
    ruby.append(glyph, reading);
    return ruby;
  });

  button.setAttribute("aria-label", text);
  button.replaceChildren(...glyphs);
  button.disabled = false;
  return { button, glyphs, start: Number(button.dataset.start) };
});

let position = Number(timeline.value);
let activeIndex = -1;
let frameId = null;
let startedAt;
let autoplayObserver;

function render() {
  const index = lines.findLastIndex((line) => line.start <= position);
  if (index !== activeIndex) {
    activeIndex = index;
    player.style.setProperty("--line-index", index);
    lines.forEach(({ button }, lineIndex) => {
      const current = lineIndex === index;
      button.classList.toggle("is-current", current);
      button.classList.toggle("is-past", lineIndex < index);
      button.tabIndex = current ? 0 : -1;
      button.setAttribute("aria-current", String(current));
    });
  }

  const { glyphs, start } = lines[index];
  const end = lines[index + 1]?.start ?? duration;
  const syllablePosition = (position - start) / (end - start) * glyphs.length;
  glyphs.forEach((glyph, glyphIndex) => {
    const fill = Math.min(1, Math.max(0, syllablePosition - glyphIndex)) * 100;
    glyph.style.setProperty("--fill", `${fill.toFixed(1)}%`);
  });

  timeline.value = position;
  timeline.style.setProperty("--progress", `${position / duration * 100}%`);
  const seconds = Math.floor(position);
  const time = `0:${String(seconds).padStart(2, "0")}`;
  if (timeLabel.textContent !== time || !timeline.hasAttribute("aria-valuetext")) {
    timeLabel.textContent = time;
    timeline.setAttribute("aria-valuetext", `第 ${seconds} 秒，共 ${Math.floor(duration)} 秒`);
  }
}

function tick(now) {
  position = Math.min(duration, (now - startedAt) / 1000);
  render();
  if (position === duration) {
    pause();
  } else {
    frameId = requestAnimationFrame(tick);
  }
}

function play() {
  if (position === duration) seek(0);
  startedAt = performance.now() - position * 1000;
  player.classList.add("is-playing");
  playButton.setAttribute("aria-label", "暂停演示");
  frameId = requestAnimationFrame(tick);
}

function pause() {
  if (frameId === null) return;
  cancelAnimationFrame(frameId);
  frameId = null;
  player.classList.remove("is-playing");
  playButton.setAttribute("aria-label", position === duration ? "重播演示" : "播放演示");
}

function seek(time) {
  autoplayObserver?.disconnect();
  position = time;
  startedAt = performance.now() - position * 1000;
  render();
  if (frameId === null) {
    playButton.setAttribute("aria-label", position === duration ? "重播演示" : "播放演示");
  }
}

playButton.addEventListener("click", () => {
  autoplayObserver?.disconnect();
  if (frameId === null) play();
  else pause();
});

timeline.addEventListener("input", () => seek(Number(timeline.value)));
player.querySelector('[data-action="previous"]').addEventListener("click", () => {
  seek(lines[Math.max(0, activeIndex - 1)].start);
});
player.querySelector('[data-action="next"]').addEventListener("click", () => {
  seek(lines[Math.min(lines.length - 1, activeIndex + 1)].start);
});
lines.forEach(({ button, start }) => button.addEventListener("click", () => seek(start)));

player.querySelectorAll("[data-option]").forEach((button) => {
  button.addEventListener("click", () => {
    const enabled = button.getAttribute("aria-pressed") === "false";
    button.setAttribute("aria-pressed", String(enabled));
    player.dataset[button.dataset.option] = enabled ? "on" : "off";
  });
});

document.addEventListener("visibilitychange", () => {
  if (document.hidden) pause();
});

render();
player.closest("figure").querySelectorAll("[data-interactive]").forEach((element) => {
  element.hidden = false;
});

if ("IntersectionObserver" in window && !window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
  const minimumVisibleRatio = 0.25;
  autoplayObserver = new IntersectionObserver(([entry]) => {
    if (entry.intersectionRatio < minimumVisibleRatio || document.hidden) return;
    autoplayObserver.disconnect();
    play();
  }, { threshold: minimumVisibleRatio });
  autoplayObserver.observe(player);
}
