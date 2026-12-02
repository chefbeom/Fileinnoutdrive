import { matchesSearchItem } from "@/utils/fileSearch.js";

export const PHOTO_DENSITY_ORDER = ["compact", "normal", "large", "xlarge"];

export const PHOTO_DENSITY_LABELS = {
  compact: "작게",
  normal: "보통",
  large: "크게",
  xlarge: "특대",
};

export function filterPhotoItems(
  photos = [],
  {
    vaultOnly = false,
    scopeFilter = "all",
    categoryFilter = "all",
    activeMonthJump = "all",
    searchQuery = "",
    extensionFilter = "all",
  } = {}
) {
  return photos.filter((photo) => {
    if (!photo) return false;
    if (!vaultOnly) {
      if (scopeFilter === "owned" && photo.sharedWithMe) return false;
      if (scopeFilter === "shared" && !photo.sharedWithMe) return false;
    }
    if (categoryFilter !== "all" && photo.photoCategory !== categoryFilter) return false;
    if (activeMonthJump !== "all" && photo.yearMonthKey !== activeMonthJump) return false;

    return matchesSearchItem({
      name: photo.name,
      extension: photo.extension,
      isFolder: false,
      searchQuery,
      extensionFilter,
      extraSearchText: [photo.displayTitle, photo.yearMonthLabel, photo.dayLabel, photo.folderPathLabel],
    });
  });
}

export function sortPhotoItems(photos = [], sortOrder = "date-desc") {
  const copy = [...photos];
  switch (sortOrder) {
    case "date-asc":
      return copy.sort((a, b) => a.effectiveDateMs - b.effectiveDateMs);
    case "name-asc":
      return copy.sort((a, b) => String(a.name || "").localeCompare(String(b.name || ""), "ko-KR"));
    case "size-desc":
      return copy.sort((a, b) => (b.sizeBytes || 0) - (a.sizeBytes || 0));
    case "date-desc":
    default:
      return copy.sort((a, b) => b.effectiveDateMs - a.effectiveDateMs);
  }
}

export function groupPhotosTimeline(photos = []) {
  const monthMap = new Map();
  for (const photo of photos) {
    if (!monthMap.has(photo.yearMonthKey)) {
      monthMap.set(photo.yearMonthKey, {
        yearMonthKey: photo.yearMonthKey,
        yearMonthLabel: photo.yearMonthLabel,
        daysMap: new Map(),
        allPhotoIds: [],
      });
    }
    const monthGroup = monthMap.get(photo.yearMonthKey);
    monthGroup.allPhotoIds.push(String(photo.id));

    if (!monthGroup.daysMap.has(photo.dayKey)) {
      monthGroup.daysMap.set(photo.dayKey, {
        dayKey: photo.dayKey,
        dayLabel: photo.dayLabel,
        photos: [],
        photoIds: [],
      });
    }
    const dayGroup = monthGroup.daysMap.get(photo.dayKey);
    dayGroup.photos.push(photo);
    dayGroup.photoIds.push(String(photo.id));
  }

  return Array.from(monthMap.values()).map((m) => ({
    yearMonthKey: m.yearMonthKey,
    yearMonthLabel: m.yearMonthLabel,
    allPhotoIds: m.allPhotoIds,
    days: Array.from(m.daysMap.values()),
  }));
}

export function getPhotoGridColumnsClass(density) {
  switch (density) {
    case "compact":
      return "grid-cols-3 sm:grid-cols-5 md:grid-cols-6 lg:grid-cols-8 xl:grid-cols-10 gap-1.5";
    case "large":
      return "grid-cols-1 sm:grid-cols-2 md:grid-cols-3 lg:grid-cols-4 gap-4";
    case "xlarge":
      return "grid-cols-1 md:grid-cols-2 xl:grid-cols-2 gap-5";
    case "normal":
    default:
      return "grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 xl:grid-cols-6 gap-2.5";
  }
}

export function getAlbumGridColumnsClass(density) {
  switch (density) {
    case "compact":
      return "grid-cols-2 gap-3 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 xl:grid-cols-6";
    case "large":
      return "grid-cols-1 gap-5 md:grid-cols-2 xl:grid-cols-3";
    case "xlarge":
      return "grid-cols-1 gap-6 lg:grid-cols-2";
    case "normal":
    default:
      return "grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4";
  }
}

export function getPhotoThumbAspectClass(aspect) {
  switch (aspect) {
    case "portrait":
      return "aspect-[3/4]";
    case "landscape":
      return "aspect-[4/3]";
    case "square":
    default:
      return "aspect-square";
  }
}

export function getPhotoThumbFitClass(fit) {
  return fit === "contain" ? "object-contain bg-slate-950" : "object-cover";
}
