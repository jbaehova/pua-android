// The page reads the same without this file. It adds the copy buttons.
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
})();
