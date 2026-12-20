"use client";

import Link from "next/link";
import { useCallback, useEffect, useState } from "react";
import { useAuth } from "@/context/AuthContext";
import * as storeApi from "@/lib/api/store-api";
import { ApiError, type OrderResponse } from "@/lib/api/types";
import { formatCurrency, formatDateTime, shortUuid } from "@/lib/format";
import { ErrorBanner } from "@/components/ErrorBanner";
import { StatusBadge } from "@/components/StatusBadge";

export default function OrdersPage() {
  const { user, authLoading } = useAuth();
  const [orders, setOrders] = useState<OrderResponse[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<ApiError | null>(null);

  const loadOrders = useCallback(async () => {
    if (!user) {
      setOrders([]);
      setError(null);
      setLoading(false);
      return;
    }
    setLoading(true);
    setError(null);
    try {
      const fetched = await storeApi.listOrders();
      const sorted = [...fetched].sort((a, b) => {
        const aTime = new Date(a.placedAt ?? a.createdAt).getTime();
        const bTime = new Date(b.placedAt ?? b.createdAt).getTime();
        return bTime - aTime;
      });
      setOrders(sorted);
    } catch (err) {
      setError(
        err instanceof ApiError
          ? err
          : new ApiError({
              status: 0,
              title: "Failed to Load Orders",
              detail: err instanceof Error ? err.message : "Could not load orders.",
            })
      );
    } finally {
      setLoading(false);
    }
  }, [user]);

  useEffect(() => {
    if (authLoading) {
      return;
    }
    if (!user) {
      queueMicrotask(() => {
        setOrders([]);
        setError(null);
        setLoading(false);
      });
      return;
    }
    let active = true;
    storeApi
      .listOrders()
      .then((fetched) => {
        if (!active) return;
        const sorted = [...fetched].sort((a, b) => {
          const aTime = new Date(a.placedAt ?? a.createdAt).getTime();
          const bTime = new Date(b.placedAt ?? b.createdAt).getTime();
          return bTime - aTime;
        });
        setOrders(sorted);
        setError(null);
      })
      .catch((err) => {
        if (!active) return;
        setError(
          err instanceof ApiError
            ? err
            : new ApiError({
                status: 0,
                title: "Failed to Load Orders",
                detail: err instanceof Error ? err.message : "Could not load orders.",
              })
        );
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [authLoading, user]);

  if (authLoading) {
    return (
      <div className="space-y-3">
        {[1, 2, 3].map((row) => (
          <div
            key={row}
            className="h-20 animate-pulse rounded-2xl border border-slate-200 bg-white"
          />
        ))}
      </div>
    );
  }

  if (!user) {
    return (
      <div className="mx-auto max-w-lg rounded-2xl border border-slate-200 bg-white p-10 text-center shadow-xs">
        <h1 className="text-xl font-bold text-slate-900">Sign in to view your orders</h1>
        <p className="mt-2 text-sm text-slate-600">
          Orders are scoped to your authenticated customer account (ADR-006).
        </p>
        <Link
          href="/login?next=/orders"
          className="mt-6 inline-flex items-center justify-center rounded-xl bg-emerald-600 px-5 py-2.5 text-sm font-semibold text-white hover:bg-emerald-700"
        >
          Sign in
        </Link>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-end">
        <div>
          <h1 className="text-2xl font-bold tracking-tight text-slate-900">Orders</h1>
          <p className="mt-1 text-sm text-slate-600">
            Recent orders persisted in PostgreSQL with atomic stock reservation.
          </p>
        </div>
        <button
          type="button"
          onClick={() => void loadOrders()}
          disabled={loading}
          className="inline-flex items-center justify-center rounded-xl border border-slate-200 bg-white px-4 py-2 text-sm font-semibold text-slate-700 shadow-xs hover:bg-slate-50 disabled:opacity-50"
        >
          Refresh
        </button>
      </div>

      {error ? (
        <ErrorBanner
          error={error}
          action={{ label: "Retry", onClick: () => void loadOrders() }}
        />
      ) : null}

      {loading && orders.length === 0 ? (
        <div className="space-y-3">
          {[1, 2, 3].map((row) => (
            <div
              key={row}
              className="h-20 animate-pulse rounded-2xl border border-slate-200 bg-white"
            />
          ))}
        </div>
      ) : orders.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-slate-300 bg-white px-6 py-16 text-center">
          <p className="text-base font-semibold text-slate-900">No orders yet</p>
          <p className="mt-1 text-sm text-slate-500">
            Place your first order from the store to see it listed here.
          </p>
          <Link
            href="/"
            className="mt-5 inline-flex items-center rounded-xl bg-emerald-600 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-700"
          >
            Browse Store
          </Link>
        </div>
      ) : (
        <div className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-xs">
          <div className="overflow-x-auto">
            <table className="w-full min-w-[640px] divide-y divide-slate-200 text-left text-sm">
              <thead className="bg-slate-50 text-xs font-semibold uppercase tracking-wider text-slate-500">
                <tr>
                  <th className="px-5 py-3">Order ID</th>
                  <th className="px-5 py-3">Status</th>
                  <th className="px-5 py-3">Items</th>
                  <th className="px-5 py-3">Total</th>
                  <th className="px-5 py-3">Placed</th>
                  <th className="px-5 py-3 text-right">Action</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {orders.map((order) => {
                  const unitCount = order.items.reduce((sum, item) => sum + item.quantity, 0);
                  return (
                    <tr key={order.id} className="hover:bg-slate-50/70">
                      <td className="px-5 py-4 font-mono text-xs font-medium text-slate-700">
                        {shortUuid(order.id)}
                      </td>
                      <td className="px-5 py-4">
                        <StatusBadge status={order.status} />
                      </td>
                      <td className="px-5 py-4 text-slate-600 tabular-nums">
                        {unitCount} {unitCount === 1 ? "unit" : "units"}
                      </td>
                      <td className="px-5 py-4 font-semibold text-slate-900 tabular-nums">
                        {formatCurrency(order.totalAmount)}
                      </td>
                      <td className="px-5 py-4 text-slate-500">
                        {formatDateTime(order.placedAt ?? order.createdAt)}
                      </td>
                      <td className="px-5 py-4 text-right">
                        <Link
                          href={`/orders/${order.id}`}
                          className="font-semibold text-emerald-700 hover:underline"
                        >
                          View Details
                        </Link>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </div>
      )}
    </div>
  );
}
