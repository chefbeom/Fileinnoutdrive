import { matchesSearchItem } from "@/utils/fileSearch.js";

export const MEDIA_DENSITY_ORDER = ["compact", "normal", "large", "xlarge"];

export function getMediaGridColsClass(density) {
  switch (density) {
    case "compact":
      return "grid-cols-2 gap-2.5 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 xl:grid-cols-6";
    case "large":
      return "grid-cols-1 gap-5 md:grid-cols-2 xl:grid-cols-3";
    case "xlarge":
      return "grid-cols-1 gap-6 lg:grid-cols-2";
    case "normal":
    default:
      return "grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4";
  }
}

export function getSeriesGridColsClass(density) {
  switch (density) {
    case "compact":
      return "grid-cols-2 gap-3 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 xl:grid-cols-6";
    case "large":
      return "grid-cols-1 gap-5 md:grid-cols-2 xl:grid-cols-3";
    case "xlarge":
      return "grid-cols-1 gap-6 lg:grid-cols-2";
    case "normal":
    default:
      return "grid-cols-1 gap-5 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4";
  }
}

export function getMediaThumbAspectClass(aspect) {
  switch (aspect) {
    case "classic":
      return "aspect-[4/3]";
    case "square":
      return "aspect-square";
    case "poster":
      return "aspect-[3/4]";
    case "video":
    default:
      return "aspect-video";
  }
}

export function getMediaListThumbSizeClass(density) {
  switch (density) {
    case "compact":
      return "h-11 w-20";
    case "large":
      return "h-24 w-44 max-sm:h-20 max-sm:w-32";
    case "xlarge":
      return "h-32 w-56 max-sm:h-24 max-sm:w-40";
    case "normal":
    default:
      return "h-16 w-28 max-sm:h-14 max-sm:w-24";
  }
}

export function filterMediaItems(
  items = [],
  { vaultOnly = false, scopeFilter = "all", statusFilter = "all", searchQuery = "", extensionFilter = "all" } = {}
) {
  return items.filter((item) => {
    if (!item) return false;

    if (!vaultOnly) {
      if (scopeFilter === "owned" && item.sharedWithMe) return false;
      if (scopeFilter === "shared" && !item.sharedWithMe) return false;
    }

    if (statusFilter !== "all" && item.mediaKind === "video") {
      if (statusFilter !== item.watchState) return false;
    }

    const matchesQueryAndExt = matchesSearchItem({
      name: item.name,
      extension: item.extension,
      isFolder: false,
      searchQuery,
      extensionFilter,
      extraSearchText: [item.displayTitle, item.folderPathLabel, item.ownerName],
    });
    return matchesQueryAndExt;
  });
}

export function sortMediaItems(items = [], option = "added-desc") {
  const copy = [...items];
  switch (option) {
    case "watched-desc":
      return copy.sort((a, b) => (b.lastWatchedAtMs || 0) - (a.lastWatchedAtMs || 0));
    case "duration-desc":
      return copy.sort((a, b) => (b.durationSeconds || 0) - (a.durationSeconds || 0));
    case "name-asc":
      return copy.sort((a, b) => String(a.name || "").localeCompare(String(b.name || ""), "ko-KR"));
    case "size-desc":
      return copy.sort((a, b) => (b.sizeBytes || 0) - (a.sizeBytes || 0));
    case "added-desc":
    default:
      return copy.sort((a, b) => (b.uploadedAtMs || b.lastModifiedMs || 0) - (a.uploadedAtMs || a.lastModifiedMs || 0));
  }
}

export function formatRemovedSeriesTimestamp(isoStr) {
  if (!isoStr) return "";
  const d = new Date(isoStr);
  if (Number.isNaN(d.getTime())) return "";
  const pad = (v) => String(v).padStart(2, "0");
  return `${pad(d.getMonth() + 1)}.${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}
