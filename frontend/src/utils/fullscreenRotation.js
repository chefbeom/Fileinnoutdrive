export function normalizeRotationDeg(deg) {
  const numeric = Number(deg);
  if (!Number.isFinite(numeric)) {
    return 0;
  }
  const normalized = (((Math.round(numeric / 90) * 90) % 360) + 360) % 360;
  return normalized;
}

export function nextRotationDeg(deg, step = 90) {
  return normalizeRotationDeg(normalizeRotationDeg(deg) + step);
}

export function isQuarterTurnRotation(deg) {
  return normalizeRotationDeg(deg) % 180 === 90;
}

export function buildRotatedVideoStyle(deg) {
  const normalized = normalizeRotationDeg(deg);
  if (normalized === 0) {
    return {};
  }
  if (isQuarterTurnRotation(normalized)) {
    return {
      width: "100cqh",
      height: "100cqw",
      maxWidth: "none",
      maxHeight: "none",
      transform: `rotate(${normalized}deg)`,
    };
  }
  return {
    transform: `rotate(${normalized}deg)`,
  };
}

export function buildRotatedImageStyle(deg, extraTransform = "") {
  const normalized = normalizeRotationDeg(deg);
  const parts = [];
  const prefix = String(extraTransform || "").trim();
  if (prefix) {
    parts.push(prefix);
  }
  if (normalized !== 0 || prefix) {
    parts.push(`rotate(${normalized}deg)`);
  }
  const style = {};
  if (parts.length > 0) {
    style.transform = parts.join(" ");
  }
  if (isQuarterTurnRotation(normalized)) {
    style.maxWidth = "100cqh";
    style.maxHeight = "100cqw";
  }
  return style;
}

export function getFullscreenElement() {
  if (typeof document === "undefined") {
    return null;
  }
  return document.fullscreenElement || document.webkitFullscreenElement || null;
}

export function tryUnlockScreenOrientation() {
  try {
    const orientation = typeof window !== "undefined" ? window.screen?.orientation : null;
    if (orientation && typeof orientation.unlock === "function") {
      orientation.unlock();
    }
  } catch {
    // Ignore unsupported or disallowed screen orientation unlock attempts
  }
}

export async function requestElementFullscreen(targetEl, fallbackVideoEl = null) {
  if (targetEl && typeof targetEl.requestFullscreen === "function") {
    try {
      await targetEl.requestFullscreen();
      return true;
    } catch {
      return false;
    }
  }
  if (targetEl && typeof targetEl.webkitRequestFullscreen === "function") {
    targetEl.webkitRequestFullscreen();
    return true;
  }
  if (fallbackVideoEl && typeof fallbackVideoEl.webkitEnterFullscreen === "function") {
    fallbackVideoEl.webkitEnterFullscreen();
    return true;
  }
  return false;
}

export async function exitDocumentFullscreen() {
  if (typeof document === "undefined") {
    return false;
  }
  if (typeof document.exitFullscreen === "function") {
    try {
      await document.exitFullscreen();
      return true;
    } catch {
      return false;
    }
  }
  if (typeof document.webkitExitFullscreen === "function") {
    document.webkitExitFullscreen();
    return true;
  }
  return false;
}
