import { beforeEach, describe, expect, it, vi } from "vitest";

import sseApi from "./sseApi.js";

const eventSourceState = vi.hoisted(() => ({
  instances: [],
}));

vi.mock("event-source-polyfill", () => {
  class EventSourcePolyfill {
    static CLOSED = 2;

    constructor(url, options) {
      this.url = url;
      this.options = options;
      this.readyState = 1;
      this.listeners = new Map();
      this.close = vi.fn();
      eventSourceState.instances.push(this);
    }

    addEventListener(eventName, listener) {
      this.listeners.set(eventName, listener);
    }

    emitJson(eventName, payload) {
      this.listeners.get(eventName)?.({ data: JSON.stringify(payload) });
    }
  }

  return { EventSourcePolyfill };
});

describe("sseApi", () => {
  beforeEach(() => {
    eventSourceState.instances.length = 0;
    vi.clearAllMocks();
  });

  it("uses one connection to parse and route every application event", () => {
    const handlers = {
      onConnect: vi.fn(),
      onNotification: vi.fn(),
      onNewMessage: vi.fn(),
      onChatPreviewUpdated: vi.fn(),
      onError: vi.fn(),
    };

    const connection = sseApi.connectRealtimeSse({
      userId: 7,
      accessToken: "access-token",
      ...handlers,
    });

    expect(eventSourceState.instances).toHaveLength(1);
    expect(connection.options.headers).toEqual({ Authorization: "Bearer access-token" });

    connection.onopen({ type: "open" });
    connection.emitJson("notification", { id: "notification" });
    connection.emitJson("new-message", { id: "message" });
    connection.emitJson("chat-preview-update", { id: "preview" });

    expect(handlers.onConnect).toHaveBeenCalledTimes(1);
    expect(handlers.onNotification).toHaveBeenCalledWith({ id: "notification" });
    expect(handlers.onNewMessage).toHaveBeenCalledWith({ id: "message" });
    expect(handlers.onChatPreviewUpdated).toHaveBeenCalledWith({ id: "preview" });
  });

  it("hands fatal errors to the owner after closing the connection", () => {
    const onError = vi.fn();
    const connection = sseApi.connectRealtimeSse({ onError });
    const error = new Error("connection closed");
    connection.readyState = 2;

    connection.onerror(error);

    expect(connection.close).toHaveBeenCalledTimes(1);
    expect(onError).toHaveBeenCalledWith(error);
  });

  it("lets the EventSource polyfill handle non-fatal reconnects", () => {
    const onError = vi.fn();
    const connection = sseApi.connectRealtimeSse({ onError });
    connection.readyState = 0;

    connection.onerror(new Error("reconnecting"));

    expect(connection.close).not.toHaveBeenCalled();
    expect(onError).not.toHaveBeenCalled();
  });

  it("closes immediately and reports fatal error on 401/403 status even if readyState is connecting", () => {
    const onError = vi.fn();
    const connection = sseApi.connectRealtimeSse({ onError });
    connection.readyState = 0;
    const authError = Object.assign(new Error("Unauthorized"), { status: 401 });

    connection.onerror(authError);

    expect(connection.close).toHaveBeenCalledTimes(1);
    expect(onError).toHaveBeenCalledWith(authError);
  });
});
