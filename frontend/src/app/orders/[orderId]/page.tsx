"use client";

import Link from "next/link";
import { useParams, useSearchParams } from "next/navigation";
import { Suspense, useCallback, useEffect, useState } from "react";
import { useAuth } from "@/context/AuthContext";
import { useStore } from "@/context/StoreContext";
import * as storeApi from "@/lib/api/store-api";
import { ApiError, type OrderResponse } from "@/lib/api/types";
import { formatCurrency, formatDateTime } from "@/lib/format";
import { ErrorBanner } from "@/components/ErrorBanner";
import { StatusBadge } from "@/components/StatusBadge";

function OrderDetailContent() {
  const params = useParams<{ orderId: string }>();
  const searchParams = useSearchParams();
  const { user, authLoading } = useAuth();
  const { productsById } = useStore();

  const orderId = params.orderId;
  const justPlaced = searchParams.get("placed") === "1";
  const replayed = searchParams.get("replayed") === "1";

  const [order, setOrder] = useState<OrderResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<ApiError | null>(null);

  const loadOrder = useCallback(async () => {
    if (!user) {
      setOrder(null);
      setError(null);
      setLoading(false);
      return;
    }
    setLoading(true);
    setError(null);
    try {
      const fetched = await storeApi.getOrder(orderId);
      setOrder(fetched);
    } catch (err) {
      setError(
        err instanceof ApiError
          ? err
          : new ApiError({
              status: 0,
              title: "Failed to Load Order",
              detail: err instanceof Error ? err.message : "Could not load order.",
            })
      );
    } finally {
      setLoading(false);
    }
  }, [orderId, user]);

  useEffect(() => {
    if (authLoading) {
      return;
    }
    if (!user) {
      queueMicrotask(() => {
        setOrder(null);
        setError(null);
        setLoading(false);
      });
      return;
    }
    let active = true;
    storeApi
      .getOrder(orderId)
      .then((fetched) => {
        if (!active) return;
        setOrder(fetched);
        setError(null);
      })
      .catch((err) => {
        if (!active) return;
        setError(
          err instanceof ApiError
            ? err
            : new ApiError({
                status: 0,
                title: "Failed to Load Order",
                detail: err instanceof Error ? err.message : "Could not load order.",
              })
        );
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [orderId, authLoading, user]);

  if (authLoading || loading) {
    return (
      <div className="mx-auto max-w-4xl space-y-4">
        <div className="h-8 w-40 animate-pulse rounded-lg bg-slate-200" />
        <div className="h-64 animate-pulse rounded-2xl border border-slate-200 bg-white" />
      </div>
    );
  }

  if (!user) {
    return (
      <div className="mx-auto max-w-lg rounded-2xl border border-slate-200 bg-white p-10 text-center shadow-xs">
        <h1 className="text-xl font-bold text-slate-900">Sign in to view this order</h1>
        <p className="mt-2 text-sm text-slate-600">
          Order details are protected and require authentication.
        </p>
        <Link
          href={`/login?next=${encodeURIComponent(`/orders/${orderId}`)}`}
          className="mt-6 inline-flex items-center justify-center rounded-xl bg-emerald-600 px-5 py-2.5 text-sm font-semibold text-white hover:bg-emerald-700"
        >
          Sign in
        </Link>
      </div>
    );
  }

  if (error || !order) {
    return (
      <div className="mx-auto max-w-2xl space-y-4">
        <Link href="/orders" className="text-sm font-medium text-emerald-700 hover:underline">
          ← Back to Orders
        </Link>
        <ErrorBanner
          error={
            error ??
            new ApiError({
              status: 404,
              title: "Order Not Found",
              detail: `No order found with ID ${orderId}.`,
            })
          }
          action={{ label: "Retry", onClick: () => void loadOrder() }}
        />
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-4xl space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <Link href="/orders" className="text-sm font-medium text-emerald-700 hover:underline">
          ← Back to Orders
        </Link>
        <Link
          href="/"
          className="rounded-xl border border-slate-200 bg-white px-3.5 py-1.5 text-sm font-semibold text-slate-700 hover:bg-slate-50"
        >
          Continue Shopping
        </Link>
      </div>

      {justPlaced ? (
        <div
          role="status"
          className="rounded-xl border border-emerald-200 bg-emerald-50 p-4 text-sm text-emerald-950"
        >
          <p className="font-semibold">
            {replayed
              ? "Order already existed (idempotent replay)"
              : "Order confirmed and stock reserved!"}
          </p>
          <p className="mt-1 text-emerald-900/85">
            {replayed
              ? "The backend returned the existing order for this idempotency key without reserving stock twice."
              : "Inventory was decremented atomically and your cart has been cleared."}
          </p>
        </div>
      ) : null}

      <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs">
        <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-start">
          <div>
            <p className="text-xs font-semibold uppercase tracking-wider text-slate-500">
              Order ID
            </p>
            <h1 className="mt-1 break-all font-mono text-lg font-bold text-slate-900">
              {order.id}
            </h1>
          </div>
          <StatusBadge status={order.status} />
        </div>

        <dl className="mt-6 grid grid-cols-1 gap-4 border-t border-slate-100 pt-5 text-sm sm:grid-cols-3">
          <div>
            <dt className="text-xs font-medium text-slate-500">Customer</dt>
            <dd className="mt-1 font-semibold text-slate-900">
              {order.customerId !== null ? `Customer #${order.customerId}` : "Guest"}
            </dd>
          </div>
          <div>
            <dt className="text-xs font-medium text-slate-500">Placed At</dt>
            <dd className="mt-1 font-semibold text-slate-900">
              {formatDateTime(order.placedAt ?? order.createdAt)}
            </dd>
          </div>
          <div>
            <dt className="text-xs font-medium text-slate-500">Idempotency Key</dt>
            <dd className="mt-1 break-all font-mono text-xs text-slate-700">
              {order.idempotencyKey}
            </dd>
          </div>
        </dl>
      </section>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-5">
        <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs lg:col-span-3">
          <h2 className="text-base font-bold text-slate-900">Order Items</h2>
          <div className="mt-4 overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="border-b border-slate-200 text-xs font-semibold uppercase tracking-wider text-slate-500">
                <tr>
                  <th className="pb-2.5 pr-3">Product</th>
                  <th className="pb-2.5 px-3 text-right">Qty</th>
                  <th className="pb-2.5 px-3 text-right">Unit Price</th>
                  <th className="pb-2.5 pl-3 text-right">Total</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {order.items.map((item) => {
                  const product = productsById[item.productId];
                  return (
                    <tr key={item.id}>
                      <td className="py-3 pr-3">
                        <p className="font-semibold text-slate-900">
                          {product?.name ?? `Product #${item.productId}`}
                        </p>
                        {product?.sku ? (
                          <p className="font-mono text-[11px] text-slate-400">{product.sku}</p>
                        ) : null}
                      </td>
                      <td className="py-3 px-3 text-right text-slate-700 tabular-nums">
                        {item.quantity}
                      </td>
                      <td className="py-3 px-3 text-right text-slate-700 tabular-nums">
                        {formatCurrency(item.unitPrice)}
                      </td>
                      <td className="py-3 pl-3 text-right font-semibold text-slate-900 tabular-nums">
                        {formatCurrency(item.lineTotal)}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
              <tfoot>
                <tr className="border-t border-slate-200">
                  <td colSpan={3} className="pt-3 text-right text-sm font-semibold text-slate-700">
                    Order Total
                  </td>
                  <td className="pt-3 pl-3 text-right text-lg font-bold text-slate-900 tabular-nums">
                    {formatCurrency(order.totalAmount)}
                  </td>
                </tr>
              </tfoot>
            </table>
          </div>
        </section>

        <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs lg:col-span-2">
          <h2 className="text-base font-bold text-slate-900">Status History</h2>
          <ol className="mt-4 space-y-4">
            {order.statusHistory.map((entry, idx) => {
              const isLast = idx === order.statusHistory.length - 1;
              return (
                <li key={entry.id} className="relative flex gap-3">
                  <div className="flex flex-col items-center">
                    <span
                      className={`mt-1 h-3 w-3 rounded-full ring-4 ${
                        entry.status === "CONFIRMED"
                          ? "bg-emerald-600 ring-emerald-100"
                          : entry.status === "PENDING"
                            ? "bg-amber-500 ring-amber-100"
                            : "bg-rose-500 ring-rose-100"
                      }`}
                    />
                    {!isLast ? <span className="mt-1 w-0.5 flex-1 bg-slate-200" /> : null}
                  </div>
                  <div className="pb-2">
                    <StatusBadge status={entry.status} />
                    <p className="mt-1 text-xs text-slate-500">
                      {formatDateTime(entry.occurredAt)}
                    </p>
                    {entry.reason ? (
                      <p className="mt-1 text-xs text-slate-600">{entry.reason}</p>
                    ) : null}
                  </div>
                </li>
              );
            })}
          </ol>
        </section>
      </div>
    </div>
  );
}

export default function OrderDetailPage() {
  return (
    <Suspense
      fallback={
        <div className="mx-auto max-w-4xl space-y-4">
          <div className="h-8 w-40 animate-pulse rounded-lg bg-slate-200" />
          <div className="h-64 animate-pulse rounded-2xl border border-slate-200 bg-white" />
        </div>
      }
    >
      <OrderDetailContent />
    </Suspense>
  );
}
