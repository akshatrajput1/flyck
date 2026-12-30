const DEFAULT_API_BASE = import.meta.env.DEV
  ? "http://localhost:8080/api/v1"
  : "/api/v1";

const API_BASE =
  (import.meta.env.VITE_API_URL as string | undefined)?.replace(/\/$/, "") ||
  DEFAULT_API_BASE;

export const SERVER_ROOT = API_BASE.replace(/\/api\/v1$/, "");

// Access token lives strictly in JS memory (never localStorage) to reduce XSS exfiltration risk.
let inMemoryAccessToken: string | null = null;

export function setAccessToken(token: string | null): void {
  inMemoryAccessToken = token;
}

export function getAccessToken(): string | null {
  return inMemoryAccessToken;
}

export function getErrorMessage(err: unknown): string {
  if (err instanceof Error) return err.message;
  return "Unexpected error occurred";
}

export async function apiFetch<T>(
  path: string,
  options: RequestInit = {},
): Promise<T> {
  const token = inMemoryAccessToken;

  const headers: Record<string, string> = {
    ...(options.body ? { "Content-Type": "application/json" } : {}),
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
    ...((options.headers as Record<string, string>) ?? {}),
  };

  const res = await fetch(`${API_BASE}${path}`, {
    ...options,
    credentials: "include",
    headers,
  });

  const text = await res.text();
  const data: unknown = text ? JSON.parse(text) : null;

  if (!res.ok) {
    const errObj = data as {
      error?: string;
      details?: string;
      retryAfterSeconds?: number;
    } | null;
    const error = new Error(
      errObj?.error || errObj?.details || `Request failed (${res.status})`,
    ) as Error & { status?: number; retryAfterSeconds?: number };
    error.status = res.status;
    if (typeof errObj?.retryAfterSeconds === "number") {
      error.retryAfterSeconds = errObj.retryAfterSeconds;
    }
    throw error;
  }

  return data as T;
}

export async function downloadAuthenticatedFile(
  path: string,
  filename: string,
): Promise<void> {
  const token = inMemoryAccessToken;
  const headers: Record<string, string> = token
    ? { Authorization: `Bearer ${token}` }
    : {};

  const res = await fetch(`${API_BASE}${path}`, {
    method: "GET",
    credentials: "include",
    headers,
  });

  if (!res.ok) {
    let message = `Request failed (${res.status})`;
    try {
      const data = (await res.json()) as { error?: string; details?: string } | null;
      message = data?.error || data?.details || message;
    } catch {
      // Non-JSON error body; keep the status-based fallback message.
    }
    throw new Error(message);
  }

  const blob = await res.blob();
  const objectUrl = URL.createObjectURL(blob);
  try {
    const link = document.createElement("a");
    link.href = objectUrl;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    link.remove();
  } finally {
    URL.revokeObjectURL(objectUrl);
  }
}
