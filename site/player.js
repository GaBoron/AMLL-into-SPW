const motionToggle = document.querySelector("[data-motion]");
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
const videos = [...document.querySelectorAll("[data-demo]")];
const sections = [...document.querySelectorAll("[data-parallax]")];
const visibleVideos = new Set();
const visibleSections = new Set();

let motionOverride = null;
let motionEnabled = !reducedMotion.matches;
let frameId = null;

function renderParallax() {
  frameId = null;
  const viewportHeight = window.innerHeight;
  const offsets = [...visibleSections].map((section) => {
    const { top, height } = section.getBoundingClientRect();
    const progress = (top + (height - viewportHeight) / 2) / ((height + viewportHeight) / 2);
    return [section, Math.max(-1, Math.min(1, progress))];
  });
  for (const [section, offset] of offsets) {
    section.style.setProperty("--parallax", offset.toFixed(3));
  }
}

function requestParallax() {
  if (!motionEnabled || frameId !== null || visibleSections.size === 0) return;
  frameId = requestAnimationFrame(renderParallax);
}

function syncVideo(video) {
  if (motionEnabled && !document.hidden && visibleVideos.has(video)) {
    if (video.paused) {
      video.muted = true;
      video.play().catch(() => {
        // Leave the poster visible when the browser disallows playback.
      });
    }
  } else if (!video.paused) {
    video.pause();
  }
}

function applyMotion() {
  motionEnabled = motionOverride ?? !reducedMotion.matches;
  motionToggle.setAttribute("aria-pressed", String(motionEnabled));
  if (motionEnabled) {
    requestParallax();
  } else {
    if (frameId !== null) cancelAnimationFrame(frameId);
    frameId = null;
    sections.forEach((section) => section.style.removeProperty("--parallax"));
  }
  videos.forEach(syncVideo);
}

if ("IntersectionObserver" in window) {
  const minimumVisible = 0.22;
  const videoObserver = new IntersectionObserver((entries) => {
    for (const { target, intersectionRatio } of entries) {
      if (intersectionRatio >= minimumVisible) visibleVideos.add(target);
      else visibleVideos.delete(target);
      syncVideo(target);
    }
  }, { threshold: minimumVisible });

  const parallaxObserver = new IntersectionObserver((entries) => {
    for (const { target, isIntersecting } of entries) {
      if (isIntersecting) visibleSections.add(target);
      else {
        visibleSections.delete(target);
        target.style.removeProperty("--parallax");
      }
    }
    requestParallax();
  });

  videos.forEach((video) => videoObserver.observe(video));
  sections.forEach((section) => parallaxObserver.observe(section));

  window.addEventListener("scroll", requestParallax, { passive: true });
  window.addEventListener("resize", requestParallax);
  document.addEventListener("visibilitychange", () => videos.forEach(syncVideo));

  motionToggle.hidden = false;
  motionToggle.addEventListener("click", () => {
    motionOverride = !motionEnabled;
    applyMotion();
  });
  reducedMotion.addEventListener("change", applyMotion);
  applyMotion();
}
