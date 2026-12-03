import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { beforeEach, describe, expect, it } from "vitest";

import { THEME_STORAGE_KEY, applyTheme, getSavedTheme, initTheme, setTheme } from "./theme";

const readSource = (relativePath) => readFileSync(resolve(process.cwd(), relativePath), "utf8");

describe("theme utility", () => {
  beforeEach(() => {
    window.localStorage.clear();
    document.documentElement.classList.remove("dark");
  });

  it("defaults to light mode when no saved theme exists", () => {
    expect(getSavedTheme()).toBe("light");
    expect(initTheme()).toBe(false);
    expect(document.documentElement.classList.contains("dark")).toBe(false);
  });

  it("applies and persists dark and light modes cleanly", () => {
    expect(setTheme(true)).toBe(true);
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe("dark");
    expect(document.documentElement.classList.contains("dark")).toBe(true);
    expect(getSavedTheme()).toBe("dark");

    expect(setTheme(false)).toBe(false);
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe("light");
    expect(document.documentElement.classList.contains("dark")).toBe(false);
    expect(getSavedTheme()).toBe("light");
  });

  it("initializes dark class from saved localStorage preference", () => {
    window.localStorage.setItem(THEME_STORAGE_KEY, "dark");
    expect(initTheme()).toBe(true);
    expect(document.documentElement.classList.contains("dark")).toBe(true);

    applyTheme("light");
    expect(document.documentElement.classList.contains("dark")).toBe(false);
  });
});

describe("light and dark mode regressions", () => {
  it("uses class-based Tailwind dark variant and synchronous theme initialization", () => {
    const mainCss = readSource("src/assets/main.css");
    const mainJs = readSource("src/main.js");
    const indexHtml = readSource("index.html");
    const introHeader = readSource("src/components/IntrodHeader.vue");

    expect(mainCss).toContain("@custom-variant dark (&:where(.dark, .dark *));");
    expect(mainJs).toContain("initTheme()");
    expect(indexHtml).toMatch(/localStorage\.getItem\(["']theme["']\)/);
    expect(indexHtml).toMatch(/classList\.add\(["']dark["']\)/);
    expect(introHeader).not.toContain('classList.remove("dark")');
    expect(introHeader).toContain("setTheme");
  });

  it("keeps theme.css base rules layered and button colors unforced", () => {
    const themeCss = readSource("src/assets/theme.css");

    expect(themeCss).toContain("@layer base {");
    expect(themeCss).not.toMatch(/\.dark\s+button\s*\{\s*color:\s*inherit;/);
    expect(themeCss).toContain(':not([class*="bg-amber-"]):not([class*="bg-yellow-"])');
    expect(themeCss).toContain(".dark .hover\\:text-white:hover");
    expect(themeCss).toContain(".dark .hover\\:bg-rose-600:hover");
  });

  it("uses theme tokens and dark overrides in modals and standalone routes", () => {
    const folderModal = readSource("src/components/function/FolderUploadStructureModal.vue");
    const folderNode = readSource("src/components/function/FolderUploadTreeNode.vue");
    const loginView = readSource("src/views/user/LoginView.vue");
    const signUpView = readSource("src/views/user/SignUpView.vue");
    const findMemberView = readSource("src/views/user/FindMember.vue");
    const paymentView = readSource("src/views/PaymentView.vue");
    const payView = readSource("src/views/Pay.vue");

    expect(folderModal).toContain("bg-[var(--bg-elevated)]");
    expect(folderModal).not.toContain("bg-slate-900");
    expect(folderNode).toContain("text-[var(--text-main)]");
    expect(loginView).toContain(":global(.dark) .login-card");
    expect(signUpView).toContain("bg-[var(--bg-elevated)]");
    expect(findMemberView).toContain("bg-[var(--bg-elevated)]");
    expect(paymentView).toContain(":global(.dark) .billing-card");
    expect(payView).toContain("bg-[var(--bg-elevated)]");
  });
});
