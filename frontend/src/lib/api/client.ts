import { getStoredToken } from "./auth-storage";
import { ApiError, type ProblemDetail } from "./types";

export interface ApiFetchResult<T> {
  data: T;
  status: number;
}

export async function apiFetch<T>(
  path: string,
  init: RequestInit = {}
): Promise<ApiFetchResult<T>> {
  const headers = new Headers(init.headers);
  if (!headers.has("Accept")) {
    headers.set("Accept", "application/json");
  }
  if (init.body !== undefined && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }
  if (!headers.has("Authorization")) {
    const token = getStoredToken();
    if (token) {
      headers.set("Authorization", `Bearer ${token}`);
    }
  }

  let response: Response;
  try {
    response = await fetch(path, {
      ...init,
      headers,
      cache: "no-store",
    });
  } catch {
    throw new ApiError({
      status: 0,
      title: "Backend Unreachable",
      detail:
        "Could not connect to the GrocerFlow API. Make sure the Spring Boot backend is running on http://localhost:8080.",
    });
  }

  if (!response.ok) {
    let problem: ProblemDetail | null = null;
    try {
      const contentType = response.headers.get("content-type") ?? "";
      if (contentType.includes("json")) {
        problem = (await response.json()) as ProblemDetail;
      }
    } catch {
      problem = null;
    }

    throw new ApiError({
      status: response.status,
      title: problem?.title ?? (response.statusText || "Request Failed"),
      detail:
        problem?.detail ??
        `Request failed with HTTP status ${response.status}.`,
      fields: problem?.fields,
    });
  }

  if (response.status === 204) {
    return { data: undefined as T, status: response.status };
  }

  const data = (await response.json()) as T;
  return { data, status: response.status };
}
