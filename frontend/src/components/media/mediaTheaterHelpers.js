export const FULLSCREEN_CONTROLS_HIDE_MS = 3000;

export const PLAYBACK_RATE_OPTIONS = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0];

export function resolveTheaterErrorMessage(isImage) {
  return isImage
    ? "이미지를 불러오지 못했습니다. 네트워크 연결을 확인하거나 다시 시도해 주세요."
    : "이 영상 코덱 또는 컨테이너 형식은 현재 브라우저에서 직접 스트리밍을 지원하지 않습니다. 다시 시도하거나 원본 파일을 다운로드해 주세요.";
}

export function isTheaterInputTarget(target) {
  const tag = String(target?.tagName || "").toLowerCase();
  return tag === "input" || tag === "textarea" || tag === "select";
}
