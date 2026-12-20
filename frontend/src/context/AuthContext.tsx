"use client";

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { clearStoredToken, getStoredToken, setStoredToken } from "@/lib/api/auth-storage";
import * as storeApi from "@/lib/api/store-api";
import {
  ApiError,
  type LoginPayload,
  type RegisterPayload,
  type UserResponse,
} from "@/lib/api/types";

interface AuthContextValue {
  user: UserResponse | null;
  authLoading: boolean;
  login: (payload: LoginPayload) => Promise<UserResponse>;
  register: (payload: RegisterPayload) => Promise<UserResponse>;
  logout: () => void;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<UserResponse | null>(null);
  const [authLoading, setAuthLoading] = useState(true);
  const initializedRef = useRef(false);

  useEffect(() => {
    if (initializedRef.current) {
      return;
    }
    initializedRef.current = true;

    const token = getStoredToken();
    if (!token) {
      queueMicrotask(() => setAuthLoading(false));
      return;
    }

    storeApi
      .getCurrentUser()
      .then((me) => {
        setUser(me);
      })
      .catch((err) => {
        if (err instanceof ApiError && err.status === 401) {
          clearStoredToken();
        }
        setUser(null);
      })
      .finally(() => {
        setAuthLoading(false);
      });
  }, []);

  const login = useCallback(async (payload: LoginPayload): Promise<UserResponse> => {
    const auth = await storeApi.login(payload);
    setStoredToken(auth.accessToken);
    setUser(auth.user);
    return auth.user;
  }, []);

  const register = useCallback(async (payload: RegisterPayload): Promise<UserResponse> => {
    const auth = await storeApi.register(payload);
    setStoredToken(auth.accessToken);
    setUser(auth.user);
    return auth.user;
  }, []);

  const logout = useCallback(() => {
    clearStoredToken();
    setUser(null);
  }, []);

  const value = useMemo<AuthContextValue>(
    () => ({
      user,
      authLoading,
      login,
      register,
      logout,
    }),
    [user, authLoading, login, register, logout]
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error("useAuth must be used within an AuthProvider");
  }
  return context;
}
