"use client";

import type { ApiError } from "@/lib/api/types";

interface ErrorBannerProps {
  error: ApiError | null;
  onDismiss?: () => void;
  action?: {
    label: string;
    onClick: () => void;
  };
  titleOverride?: string;
}

export function ErrorBanner({ error, onDismiss, action, titleOverride }: ErrorBannerProps) {
  if (!error) {
    return null;
  }

  const fieldEntries = error.fields ? Object.entries(error.fields) : [];
  const isConflict = error.status === 409;

  return (
    <div
      role="alert"
      className={`rounded-xl border p-4 text-sm ${
        isConflict
          ? "border-amber-300 bg-amber-50 text-amber-950"
          : "border-rose-200 bg-rose-50 text-rose-950"
      }`}
    >
      <div className="flex items-start justify-between gap-3">
        <div className="min-w-0 flex-1">
          <p className="font-semibold">
            {titleOverride ?? error.title}
            {error.status > 0 ? (
              <span className="ml-2 font-mono text-xs font-medium opacity-75">
                HTTP {error.status}
              </span>
            ) : null}
          </p>
          <p className="mt-1 leading-relaxed opacity-90">{error.detail}</p>
          {fieldEntries.length > 0 ? (
            <ul className="mt-2 list-inside list-disc space-y-0.5 text-xs opacity-90">
              {fieldEntries.map(([field, message]) => (
                <li key={field}>
                  <span className="font-mono font-medium">{field}</span>: {message}
                </li>
              ))}
            </ul>
          ) : null}
          {action ? (
            <button
              type="button"
              onClick={action.onClick}
              className={`mt-3 inline-flex items-center rounded-lg px-3 py-1.5 text-xs font-semibold transition-colors ${
                isConflict
                  ? "bg-amber-900 text-white hover:bg-amber-800"
                  : "bg-rose-900 text-white hover:bg-rose-800"
              }`}
            >
              {action.label}
            </button>
          ) : null}
        </div>
        {onDismiss ? (
          <button
            type="button"
            onClick={onDismiss}
            aria-label="Dismiss error"
            className="rounded-md px-2 py-1 text-xs font-medium opacity-70 hover:bg-black/5 hover:opacity-100"
          >
            Dismiss
          </button>
        ) : null}
      </div>
    </div>
  );
}
