const interval = Number(document.getElementById("used-listings")?.dataset.refreshMs);
const regionIds = ["used-summary", "used-listings", "used-footer"];
let refreshing = false;

async function refreshDetail() {
  if (document.hidden || refreshing) return;
  refreshing = true;
  try {
    const response = await fetch(location.pathname + location.search, { cache: "no-store", redirect: "error" });
    if (!response.ok || document.hidden) return;
    const page = new DOMParser().parseFromString(await response.text(), "text/html");
    const regions = regionIds.map(id => document.getElementById(id));
    const next = regionIds.map(id => page.getElementById(id));
    if (regions.some(region => !region || region.contains(document.activeElement)) || next.some(region => !region)) return;

    regions.forEach((region, index) => {
      if (region.innerHTML !== next[index].innerHTML) region.replaceChildren(...next[index].childNodes);
    });
  } catch {
    // Keep the last rendered details available for the next refresh.
  } finally {
    refreshing = false;
  }
}

if (interval > 0) window.setInterval(refreshDetail, interval);
