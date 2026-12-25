// The page reads the same without this file. It adds the copy buttons, and starts the recording when it comes into view.
(() => {
  // Code blocks in the docs get a copy button too.
  for (const pre of document.querySelectorAll(".prose pre")) {
    const b = document.createElement("button");
    b.type = "button";
    b.className = "copy";
    b.textContent = "Copy";
    b.dataset.copyFrom = "pre";
    pre.append(b);
  }

  document.addEventListener("click", async (e) => {
    const b = e.target.closest(".copy");
    if (!b) return;
    const text = b.parentElement.querySelector("code").textContent;
    try {
      await navigator.clipboard.writeText(text.trim());
      b.textContent = "Copied";
    } catch {
      b.textContent = "Select and copy";
    }
    setTimeout(() => (b.textContent = "Copy"), 1600);
  });

  // The recording plays while it is in view. It waits for a click where less motion or less data is asked for, and
  // stays paused once the reader has paused it.
  const run = document.querySelector(".run video");
  if (run && !matchMedia("(prefers-reduced-motion: reduce)").matches && !navigator.connection?.saveData) {
    let mine = false;
    const seen = new IntersectionObserver(([e]) => {
      if (e.isIntersecting) { mine = false; run.play().catch(() => {}); }
      else if (!run.paused) { mine = true; run.pause(); }
    }, { threshold: 0.4 });
    seen.observe(run);
    run.addEventListener("pause", () => { if (!mine && !run.ended) seen.disconnect(); });
  }
})();
