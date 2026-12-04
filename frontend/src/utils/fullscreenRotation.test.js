import { afterEach, describe, expect, it, vi } from "vitest";
import {
  buildRotatedImageStyle,
  buildRotatedVideoStyle,
  exitDocumentFullscreen,
  getFullscreenElement,
  isQuarterTurnRotation,
  nextRotationDeg,
  normalizeRotationDeg,
  requestElementFullscreen,
  tryUnlockScreenOrientation,
} from "./fullscreenRotation.js";

describe("fullscreenRotation utilities", () => {
  afterEach(() => {
    Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
    vi.restoreAllMocks();
  });

  it("normalizes and cycles 90-degree rotations cleanly", () => {
    expect(normalizeRotationDeg(0)).toBe(0);
    expect(normalizeRotationDeg(90)).toBe(90);
    expect(normalizeRotationDeg(-90)).toBe(270);
    expect(normalizeRotationDeg(450)).toBe(90);
    expect(nextRotationDeg(0)).toBe(90);
    expect(nextRotationDeg(90)).toBe(180);
    expect(nextRotationDeg(180)).toBe(270);
    expect(nextRotationDeg(270)).toBe(0);

    expect(isQuarterTurnRotation(0)).toBe(false);
    expect(isQuarterTurnRotation(90)).toBe(true);
    expect(isQuarterTurnRotation(180)).toBe(false);
    expect(isQuarterTurnRotation(270)).toBe(true);
  });

  it("builds container-fitted styles for quarter-turn video and image elements", () => {
    expect(buildRotatedVideoStyle(0)).toEqual({});
    expect(buildRotatedVideoStyle(90)).toEqual({
      width: "100cqh",
      height: "100cqw",
      maxWidth: "none",
      maxHeight: "none",
      transform: "rotate(90deg)",
    });
    expect(buildRotatedVideoStyle(180)).toEqual({
      transform: "rotate(180deg)",
    });
    expect(buildRotatedVideoStyle(270)).toEqual({
      width: "100cqh",
      height: "100cqw",
      maxWidth: "none",
      maxHeight: "none",
      transform: "rotate(270deg)",
    });

    expect(buildRotatedImageStyle(0)).toEqual({});
    expect(buildRotatedImageStyle(90)).toEqual({
      transform: "rotate(90deg)",
      maxWidth: "100cqh",
      maxHeight: "100cqw",
    });
    expect(buildRotatedImageStyle(90, "translate(10px, 20px) scale(2)")).toEqual({
      transform: "translate(10px, 20px) scale(2) rotate(90deg)",
      maxWidth: "100cqh",
      maxHeight: "100cqw",
    });
    expect(buildRotatedImageStyle(180, "translate(0px, 0px) scale(1)")).toEqual({
      transform: "translate(0px, 0px) scale(1) rotate(180deg)",
    });
  });

  it("handles fullscreen requests, exits, and orientation unlock safely", async () => {
    const requestFullscreen = vi.fn().mockResolvedValue(undefined);
    const webkitEnterFullscreen = vi.fn();

    expect(getFullscreenElement()).toBeNull();
    await expect(requestElementFullscreen({ requestFullscreen })).resolves.toBe(true);
    expect(requestFullscreen).toHaveBeenCalledTimes(1);

    await expect(requestElementFullscreen(null, { webkitEnterFullscreen })).resolves.toBe(true);
    expect(webkitEnterFullscreen).toHaveBeenCalledTimes(1);

    const exitFullscreen = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(document, "exitFullscreen", { value: exitFullscreen, configurable: true });
    await expect(exitDocumentFullscreen()).resolves.toBe(true);
    expect(exitFullscreen).toHaveBeenCalledTimes(1);

    const unlock = vi.fn(() => {
      throw new Error("not supported");
    });
    Object.defineProperty(window.screen, "orientation", { value: { unlock }, configurable: true });
    expect(() => tryUnlockScreenOrientation()).not.toThrow();
    expect(unlock).toHaveBeenCalledTimes(1);
  });
});
