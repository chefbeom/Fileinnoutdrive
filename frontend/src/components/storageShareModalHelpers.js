export const GIGABYTE = 1024 * 1024 * 1024;
export const TERABYTE = 1024 * GIGABYTE;

export const toLocalDatetimeInputValue = (date) => {
  const d = date instanceof Date ? date : new Date(date);
  const pad = (n) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
};

export const parseEmailText = (rawText) => {
  return String(rawText || "")
    .split(/[\s,;]+/)
    .map((item) => item.trim())
    .filter(Boolean);
};

export const toBytesFromAmountUnit = (amount, unit) => {
  const num = Number(amount || 0);
  if (!Number.isFinite(num) || num <= 0) return 0;
  return Math.round(num * (unit === "TB" ? TERABYTE : GIGABYTE));
};

export const normalizeFolderIdValue = (value) => {
  if (value === null || value === undefined || value === "") {
    return null;
  }
  const num = Number(value);
  return Number.isFinite(num) && num > 0 ? num : null;
};

export const resolveFolderPathLabel = (folderId, fileStore) => {
  const normalizedId = normalizeFolderIdValue(folderId);
  if (!normalizedId) {
    return "홈 (최상위)";
  }
  const pathSegments = typeof fileStore?.getFolderPath === "function" ? fileStore.getFolderPath(normalizedId) : [];
  if (Array.isArray(pathSegments) && pathSegments.length > 0) {
    return `홈 / ${pathSegments.map((item) => item.name).join(" / ")}`;
  }
  const matched = (fileStore?.driveFiles || []).find(
    (file) => file?.type === "folder" && Number(file?.id) === normalizedId
  );
  if (matched?.name) {
    return `홈 / ${matched.name}`;
  }
  if (Number(fileStore?.currentFolder?.id) === normalizedId && fileStore?.currentFolder?.name) {
    return `홈 / ${fileStore.currentFolder.name}`;
  }
  return `폴더 #${normalizedId}`;
};
