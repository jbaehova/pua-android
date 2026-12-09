// The page reads the same without this file. It adds the tabs of the install box and the copy buttons.
(() => {
  const box = document.querySelector("[data-install]");
  if (box) {
    const tabs = [...box.querySelectorAll('[role="tab"]')];
    const pick = (tab) => {
      for (const t of tabs) {
        const on = t === tab;
        t.setAttribute("aria-selected", String(on));
        t.tabIndex = on ? 0 : -1;
        document.getElementById(t.getAttribute("aria-controls")).hidden = !on;
      }
    };
    for (const t of tabs) {
      t.addEventListener("click", () => pick(t));
      t.addEventListener("keydown", (e) => {
        if (e.key !== "ArrowRight" && e.key !== "ArrowLeft") return;
        const next = tabs[(tabs.indexOf(t) + (e.key === "ArrowRight" ? 1 : tabs.length - 1)) % tabs.length];
        pick(next);
        next.focus();
      });
    }
    const platform = (navigator.userAgentData && navigator.userAgentData.platform) || navigator.platform || "";
    if (/win/i.test(platform)) pick(tabs[1]);
  }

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
    // The button of the install box copies the command of the tab that is open.
    const from = "copyShown" in b.dataset ? b.closest("[data-install]").querySelector(".cmd:not([hidden])") : b.parentElement;
    const text = from.querySelector("code").textContent;
    try {
      await navigator.clipboard.writeText(text.trim());
      b.textContent = "Copied";
    } catch {
      b.textContent = "Select and copy";
    }
    setTimeout(() => (b.textContent = "Copy"), 1600);
  });
})();
