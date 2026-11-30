const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
const videos = [...document.querySelectorAll("[data-demo]")];

if ("IntersectionObserver" in window) {
  const minimumVisible = 0.22;
  const visibleVideos = new Set();

  function syncVideo(video) {
    if (!reducedMotion.matches && !document.hidden && visibleVideos.has(video)) {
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

  const observer = new IntersectionObserver((entries) => {
    for (const { target, intersectionRatio } of entries) {
      if (intersectionRatio >= minimumVisible) visibleVideos.add(target);
      else visibleVideos.delete(target);
      syncVideo(target);
    }
  }, { threshold: minimumVisible });

  videos.forEach((video) => observer.observe(video));
  document.addEventListener("visibilitychange", () => videos.forEach(syncVideo));
  reducedMotion.addEventListener("change", () => videos.forEach(syncVideo));
}
