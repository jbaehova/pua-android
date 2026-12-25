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
  // stays paused once the reader has paused it. The table beside it marks the step that is on, and a time in it goes
  // to that step. Without this file the video has its own controls and the times open it on a page of its own.
  const run = document.querySelector(".run video");
  if (run) {
    const speed = 3, bar = document.querySelector(".run-bar"), [button, clock] = bar.children;
    const steps = [...document.querySelectorAll(".run-steps a")].map((a) => ({ a, row: a.closest("tr"), at: parseFloat(a.hash.slice(3)) }));
    const last = steps.at(-1).at;
    let auto = !matchMedia("(prefers-reduced-motion: reduce)").matches && !navigator.connection?.saveData;
    // The address says where to start: at zero the agent's screen is still empty.
    const start = parseFloat(new URL(run.src).hash.slice(3)) || 0;
    run.controls = run.loop = false;
    run.addEventListener("ended", () => { run.currentTime = start; play(); });
    bar.hidden = false;
    const show = () => {
      const s = Math.floor(Math.min(run.currentTime, last) * speed + 0.05);
      clock.textContent = `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
      const on = run.currentTime > 0 ? steps.findLast((x) => x.at <= run.currentTime + 0.05) : null;
      for (const x of steps) x.row.classList.toggle("now", x === on);
      button.textContent = run.paused ? "Play" : "Pause";
    };
    const play = () => { auto = true; run.play().catch(() => {}); };
    const toggle = () => { if (run.paused) play(); else { auto = false; run.pause(); } };
    button.addEventListener("click", toggle);
    run.addEventListener("click", toggle);
    for (const { a, at } of steps) a.addEventListener("click", (e) => {
      if (e.metaKey || e.ctrlKey || e.shiftKey) return;
      e.preventDefault();
      run.currentTime = at;
      play();
    });
    for (const e of ["timeupdate", "play", "pause", "seeked"]) run.addEventListener(e, show);
    new IntersectionObserver(([e]) => {
      if (!e.isIntersecting) run.pause();
      else if (auto) run.play().catch(() => {});
    }, { threshold: 0.4 }).observe(run);
    show();
  }
})();
