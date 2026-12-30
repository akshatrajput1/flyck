import {
  createContext,
  useContext,
  useEffect,
  useState,
  type ReactNode,
} from "react";
import { apiFetch, setAccessToken } from "../api/client";
import type { AuthResponse, RegisterPayload } from "../types/flyck";

interface AuthContextValue {
  auth: AuthResponse | null;
  login: (emailOrPhone: string, password: string) => Promise<AuthResponse>;
  register: (payload: RegisterPayload) => Promise<AuthResponse>;
  logout: () => void;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [auth, setAuth] = useState<AuthResponse | null>(null);

  useEffect(() => {
    // Scrub any legacy localStorage JWT left from earlier builds
    try {
      localStorage.removeItem("flyck_auth");
    } catch {
      // ignore storage errors
    }

    let active = true;
    apiFetch<AuthResponse>("/auth/refresh", { method: "POST" })
      .then((data) => {
        if (!active || !data?.token) return;
        setAccessToken(data.token);
        setAuth(data);
      })
      .catch(() => {
        if (active) {
          setAccessToken(null);
          setAuth(null);
        }
      });
    return () => {
      active = false;
    };
  }, []);

  const login = async (
    emailOrPhone: string,
    password: string,
  ): Promise<AuthResponse> => {
    const data = await apiFetch<AuthResponse>("/auth/login", {
      method: "POST",
      body: JSON.stringify({ emailOrPhone, password }),
    });
    setAccessToken(data.token);
    setAuth(data);
    return data;
  };

  const register = async (payload: RegisterPayload): Promise<AuthResponse> => {
    const data = await apiFetch<AuthResponse>("/auth/register", {
      method: "POST",
      body: JSON.stringify(payload),
    });
    setAccessToken(data.token);
    setAuth(data);
    return data;
  };

  const logout = () => {
    void apiFetch("/auth/logout", { method: "POST" }).catch(() => {
      // best-effort server revocation
    });
    setAccessToken(null);
    setAuth(null);
  };

  return (
    <AuthContext.Provider value={{ auth, login, register, logout }}>
      {children}
    </AuthContext.Provider>
  );
}

// eslint-disable-next-line react-refresh/only-export-components
export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) {
    throw new Error("useAuth must be used inside AuthProvider");
  }
  return ctx;
}
