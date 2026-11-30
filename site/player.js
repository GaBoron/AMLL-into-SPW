const motionToggle = document.querySelector("[data-motion]");
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
const header = document.querySelector(".site-header");
const videos = [...document.querySelectorAll("[data-demo]")];
const sections = [...document.querySelectorAll("[data-parallax]")];
const scrollStory = document.querySelector("[data-scroll-story]");
const scrollFrame = scrollStory.querySelector("[data-scroll-frame]");
const transitionChoices = scrollStory.querySelector("[data-transition-choices]");
const transitionButtons = [...transitionChoices.querySelectorAll("[data-transition]")];
const scrollFilms = [...scrollStory.querySelectorAll("[data-scroll-film]")];
const wrapSeconds = Number(scrollStory.dataset.wrapSeconds);
const visibleVideos = new Set();
const visibleSections = new Set();

let scrollFilm = scrollFilms.find((film) => !film.hidden);
let motionOverride = null;
let motionEnabled = !reducedMotion.matches;
let storyVisible = false;
let frameId = null;

function scrollStoryProgress() {
  const { top, height } = scrollStory.getBoundingClientRect();
  const pinTop = header.getBoundingClientRect().height;
  const travel = height - scrollFrame.getBoundingClientRect().height;
  return travel > 0 ? Math.min(1, Math.max(0, (pinTop - top) / travel)) : 0;
}

function renderScrollStory(progress) {
  scrollStory.style.setProperty("--story-progress", progress.toFixed(3));

  if (scrollFilm.preload === "none") {
    scrollFilm.preload = "auto";
    scrollFilm.load();
  }

  if (!Number.isFinite(scrollFilm.duration) || scrollFilm.seeking) return;
  // The clip's tail blends back to its opening for ordinary loops. The scroll
  // story stops at the fully revealed cover, before that return begins.
  const target = progress * Math.max(0, scrollFilm.duration - wrapSeconds);
  if (Math.abs(scrollFilm.currentTime - target) >= 1 / 30) {
    scrollFilm.currentTime = target;
  }
}

function selectTransition(button) {
  const film = scrollFilms.find((item) => item.dataset.scrollFilm === button.dataset.transition);
  if (film === scrollFilm) return;

  scrollFilm.hidden = true;
  film.hidden = false;
  scrollFilm = film;
  transitionButtons.forEach((option) => option.setAttribute("aria-pressed", String(option === button)));
  requestParallax();
}

function renderParallax() {
  frameId = null;
  const viewportHeight = window.innerHeight;
  const offsets = [...visibleSections].map((section) => {
    const { top, height } = section.getBoundingClientRect();
    const progress = (top + (height - viewportHeight) / 2) / ((height + viewportHeight) / 2);
    return [section, Math.max(-1, Math.min(1, progress))];
  });
  const storyProgress = storyVisible ? scrollStoryProgress() : null;

  for (const [section, offset] of offsets) {
    section.style.setProperty("--parallax", offset.toFixed(3));
  }
  if (storyProgress !== null) renderScrollStory(storyProgress);
}

function requestParallax() {
  if (!motionEnabled || frameId !== null || (!storyVisible && visibleSections.size === 0)) return;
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
  document.documentElement.toggleAttribute("data-page-motion", motionEnabled);
  motionToggle.setAttribute("aria-pressed", String(motionEnabled));
  if (motionEnabled) {
    requestParallax();
  } else {
    if (frameId !== null) cancelAnimationFrame(frameId);
    frameId = null;
    scrollStory.style.removeProperty("--story-progress");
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
      if (target === scrollStory) {
        storyVisible = isIntersecting;
      } else if (isIntersecting) {
        visibleSections.add(target);
      } else {
        visibleSections.delete(target);
        target.style.removeProperty("--parallax");
      }
    }
    requestParallax();
  });

  videos.forEach((video) => videoObserver.observe(video));
  sections.forEach((section) => parallaxObserver.observe(section));
  parallaxObserver.observe(scrollStory);

  window.addEventListener("scroll", requestParallax, { passive: true });
  window.addEventListener("resize", requestParallax);
  scrollFilms.forEach((film) => {
    film.addEventListener("loadedmetadata", requestParallax);
    film.addEventListener("seeked", requestParallax);
  });
  document.addEventListener("visibilitychange", () => videos.forEach(syncVideo));

  transitionChoices.hidden = false;
  transitionButtons.forEach((button) => button.addEventListener("click", () => selectTransition(button)));
  motionToggle.hidden = false;
  motionToggle.addEventListener("click", () => {
    motionOverride = !motionEnabled;
    applyMotion();
  });
  reducedMotion.addEventListener("change", applyMotion);
  applyMotion();
}
