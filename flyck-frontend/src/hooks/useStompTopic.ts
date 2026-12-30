import { useCallback, useEffect, useRef, useState } from "react";
import { Client, type StompSubscription } from "@stomp/stompjs";
import type { RiderLocationPing } from "../types/tracking";
import { getAccessToken } from "../api/client";

function resolveWsUrl(): string {
  const configured = import.meta.env.VITE_WS_URL as string | undefined;
  if (configured && configured.trim()) {
    return configured.trim();
  }
  if (import.meta.env.DEV) {
    return "ws://localhost:8080/ws";
  }
  const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
  return `${proto}//${window.location.host}/ws`;
}

const WS_URL = resolveWsUrl();

function readStoredToken(): string | null {
  return getAccessToken();
}

export function useStompTopic<T>(
  topic: string | null,
  onMessage: (payload: T) => void,
) {
  const onMessageRef = useRef(onMessage);
  const clientRef = useRef<Client | null>(null);
  const [connected, setConnected] = useState(false);

  useEffect(() => {
    onMessageRef.current = onMessage;
  }, [onMessage]);

  useEffect(() => {
    if (!topic) return;

    const token = readStoredToken();
    if (!token) return;

    let sub: StompSubscription | null = null;

    const client = new Client({
      brokerURL: WS_URL,
      reconnectDelay: 3000,
      heartbeatIncoming: 4000,
      heartbeatOutgoing: 4000,
      beforeConnect: () => {
        const freshToken = readStoredToken();
        client.connectHeaders = freshToken
          ? { Authorization: `Bearer ${freshToken}` }
          : {};
      },
      onConnect: () => {
        setConnected(true);
        sub = client.subscribe(topic, (frame) => {
          try {
            const parsed = JSON.parse(frame.body) as T;
            onMessageRef.current(parsed);
          } catch {
            onMessageRef.current(frame.body as unknown as T);
          }
        });
      },
      onDisconnect: () => setConnected(false),
      onWebSocketClose: () => setConnected(false),
      onStompError: (frame) => {
        console.error(
          "[STOMP] Broker error:",
          frame.headers["message"],
          frame.body,
        );
      },
    });

    clientRef.current = client;
    client.activate();

    return () => {
      try {
        sub?.unsubscribe();
      } catch {
        // ignore if already closed
      }
      clientRef.current = null;
      setConnected(false);
      void client.deactivate();
    };
  }, [topic]);

  const publish = useCallback((destination: string, body: unknown) => {
    const client = clientRef.current;
    if (!client?.connected) return false;
    client.publish({
      destination,
      body: typeof body === "string" ? body : JSON.stringify(body),
    });
    return true;
  }, []);

  return { connected, publish };
}

interface UseTrackingStompOptions {
  enabled: boolean;
  token?: string | null;
  subscriptions: Array<{
    topic: string;
    onMessage: (body: string) => void;
  }>;
}

export function useTrackingStomp({
  enabled,
  token,
  subscriptions,
}: UseTrackingStompOptions) {
  const clientRef = useRef<Client | null>(null);
  const subsRef =
    useRef<UseTrackingStompOptions["subscriptions"]>(subscriptions);
  const [connected, setConnected] = useState(false);

  useEffect(() => {
    subsRef.current = subscriptions;
  }, [subscriptions]);

  const topicKey = subscriptions.map((s) => s.topic).join("|");

  useEffect(() => {
    const resolvedToken = token ?? readStoredToken();
    if (!enabled || !resolvedToken) return;

    const activeSubs: StompSubscription[] = [];

    const client = new Client({
      brokerURL: WS_URL,
      reconnectDelay: 3000,
      heartbeatIncoming: 4000,
      heartbeatOutgoing: 4000,
      beforeConnect: () => {
        const freshToken = token ?? readStoredToken();
        client.connectHeaders = freshToken
          ? { Authorization: `Bearer ${freshToken}` }
          : {};
      },
      onConnect: () => {
        setConnected(true);
        subsRef.current.forEach((sub, idx) => {
          const subscription = client.subscribe(sub.topic, (frame) => {
            subsRef.current[idx]?.onMessage(frame.body);
          });
          activeSubs.push(subscription);
        });
      },
      onDisconnect: () => setConnected(false),
      onWebSocketClose: () => setConnected(false),
      onStompError: (frame) => {
        console.error(
          "[STOMP] Broker error:",
          frame.headers["message"],
          frame.body,
        );
      },
    });

    clientRef.current = client;
    client.activate();

    return () => {
      activeSubs.forEach((s) => {
        try {
          s.unsubscribe();
        } catch {
          // ignore if socket already closed
        }
      });
      clientRef.current = null;
      setConnected(false);
      void client.deactivate();
    };
  }, [enabled, token, topicKey]);

  const publishLocationPing = useCallback((ping: RiderLocationPing) => {
    const client = clientRef.current;
    if (!client?.connected) return false;
    client.publish({
      destination: `/app/rider/${ping.orderId}/ping`,
      body: JSON.stringify(ping),
    });
    return true;
  }, []);

  return { connected, publishLocationPing };
}
