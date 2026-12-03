export const THEME_STORAGE_KEY = "theme";

export function getSavedTheme() {
  if (typeof window === "undefined") {
    return "light";
  }
  try {
    return window.localStorage.getItem(THEME_STORAGE_KEY) === "dark" ? "dark" : "light";
  } catch {
    return "light";
  }
}

export function applyTheme(theme) {
  const isDark = theme === "dark";
  if (typeof document !== "undefined") {
    document.documentElement.classList.toggle("dark", isDark);
  }
  return isDark;
}

export function initTheme() {
  return applyTheme(getSavedTheme());
}

export function setTheme(isDark) {
  const normalized = isDark ? "dark" : "light";
  if (typeof window !== "undefined") {
    try {
      window.localStorage.setItem(THEME_STORAGE_KEY, normalized);
    } catch {
      // Ignore storage access failures in private browsing contexts
    }
  }
  return applyTheme(normalized);
}
