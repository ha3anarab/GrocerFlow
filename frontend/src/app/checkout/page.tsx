"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useMemo, useState, type FormEvent } from "react";
import { useStore } from "@/context/StoreContext";
import * as storeApi from "@/lib/api/store-api";
import { ApiError } from "@/lib/api/types";
import { formatCurrency } from "@/lib/format";
import { ErrorBanner } from "@/components/ErrorBanner";

function generateUuid(): string {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }
  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (ch) => {
    const rand = (Math.random() * 16) | 0;
    const value = ch === "x" ? rand : (rand & 0x3) | 0x8;
    return value.toString(16);
  });
}

export default function CheckoutPage() {
  const router = useRouter();
  const {
    cart,
    cartLoading,
    productsById,
    refreshCart,
    refreshCatalog,
    openCart,
  } = useStore();

  const [customerIdInput, setCustomerIdInput] = useState("");
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<ApiError | null>(null);
  const [keyState, setKeyState] = useState<{ signature: string; key: string }>({
    signature: "",
    key: "",
  });

  const cartSignature = useMemo(() => {
    if (!cart || cart.items.length === 0) {
      return "";
    }
    const itemsSig = [...cart.items]
      .sort((a, b) => a.productId - b.productId)
      .map((item) => `${item.productId}:${item.quantity}`)
      .join(",");
    return `${cart.id}|${itemsSig}`;
  }, [cart]);

  useEffect(() => {
    if (!cartSignature) {
      return;
    }
    let active = true;
    queueMicrotask(() => {
      if (!active) return;
      setKeyState((prev) =>
        prev.signature === cartSignature && prev.key
          ? prev
          : { signature: cartSignature, key: generateUuid() }
      );
    });
    return () => {
      active = false;
    };
  }, [cartSignature]);

  const idempotencyKey =
    keyState.signature === cartSignature ? keyState.key : "";

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!cart || cart.items.length === 0 || isSubmitting) {
      return;
    }

    setSubmitError(null);

    let parsedCustomerId: number | null = null;
    const trimmedCustomerId = customerIdInput.trim();
    if (trimmedCustomerId !== "") {
      const parsed = Number(trimmedCustomerId);
      if (!Number.isInteger(parsed) || parsed <= 0) {
        setSubmitError(
          new ApiError({
            status: 400,
            title: "Validation Error",
            detail: "Customer ID must be a positive integer or left empty.",
          })
        );
        return;
      }
      parsedCustomerId = parsed;
    }

    const activeKey = idempotencyKey || generateUuid();
    if (!idempotencyKey) {
      setKeyState({ signature: cartSignature, key: activeKey });
    }

    setIsSubmitting(true);
    try {
      const result = await storeApi.placeOrder({
        cartId: cart.id,
        idempotencyKey: activeKey,
        customerId: parsedCustomerId,
      });

      await Promise.all([refreshCart(), refreshCatalog()]);

      const params = new URLSearchParams({ placed: "1" });
      if (result.replayed) {
        params.set("replayed", "1");
      }
      router.push(`/orders/${result.order.id}?${params.toString()}`);
    } catch (err) {
      const apiErr =
        err instanceof ApiError
          ? err
          : new ApiError({
              status: 0,
              title: "Order Submission Failed",
              detail: err instanceof Error ? err.message : "Could not submit order.",
            });
      setSubmitError(apiErr);
      if (apiErr.status === 409) {
        await refreshCatalog();
      }
    } finally {
      setIsSubmitting(false);
    }
  }

  if (cartLoading) {
    return (
      <div className="mx-auto max-w-4xl space-y-4">
        <div className="h-10 w-48 animate-pulse rounded-lg bg-slate-200" />
        <div className="h-64 animate-pulse rounded-2xl border border-slate-200 bg-white" />
      </div>
    );
  }

  if (!cart || cart.items.length === 0) {
    return (
      <div className="mx-auto max-w-lg rounded-2xl border border-slate-200 bg-white p-10 text-center shadow-xs">
        <h1 className="text-xl font-bold text-slate-900">Your cart is empty</h1>
        <p className="mt-2 text-sm text-slate-600">
          Add at least one grocery item to your cart before proceeding to checkout.
        </p>
        <Link
          href="/"
          className="mt-6 inline-flex items-center justify-center rounded-xl bg-emerald-600 px-5 py-2.5 text-sm font-semibold text-white hover:bg-emerald-700"
        >
          Back to Store
        </Link>
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-4xl space-y-6">
      <div className="flex items-center justify-between gap-4">
        <div>
          <Link href="/" className="text-sm font-medium text-emerald-700 hover:underline">
            ← Back to Store
          </Link>
          <h1 className="mt-1 text-2xl font-bold tracking-tight text-slate-900">
            Checkout
          </h1>
          <p className="mt-1 text-sm text-slate-600">
            Review your items and confirm your order. Inventory is reserved atomically in a single
            transaction.
          </p>
        </div>
      </div>

      {submitError ? (
        <ErrorBanner
          error={submitError}
          titleOverride={
            submitError.status === 409
              ? "Order Rejected — Stock Conflict (Cart Preserved)"
              : undefined
          }
          action={
            submitError.status === 409
              ? { label: "Edit Cart", onClick: openCart }
              : undefined
          }
        />
      ) : null}

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-5">
        <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs lg:col-span-3">
          <div className="flex items-center justify-between">
            <h2 className="text-base font-bold text-slate-900">Order Summary</h2>
            <button
              type="button"
              onClick={openCart}
              className="text-xs font-semibold text-emerald-700 hover:underline"
            >
              Edit Cart
            </button>
          </div>

          <ul className="mt-4 divide-y divide-slate-100">
            {cart.items.map((item) => {
              const product = productsById[item.productId];
              return (
                <li key={item.id} className="flex items-center justify-between gap-4 py-3.5">
                  <div className="min-w-0">
                    <p className="text-sm font-semibold text-slate-900">
                      {product?.name ?? `Product #${item.productId}`}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-500 tabular-nums">
                      {product?.sku ? (
                        <span className="mr-2 font-mono text-slate-400">{product.sku}</span>
                      ) : null}
                      {item.quantity} × {formatCurrency(item.unitPrice)}
                    </p>
                  </div>
                  <p className="text-sm font-semibold text-slate-900 tabular-nums">
                    {formatCurrency(item.lineTotal)}
                  </p>
                </li>
              );
            })}
          </ul>

          <div className="mt-4 border-t border-slate-200 pt-4">
            <div className="flex items-center justify-between">
              <span className="text-sm font-medium text-slate-600">Total Amount</span>
              <span className="text-xl font-bold text-slate-900 tabular-nums">
                {formatCurrency(cart.subtotal)}
              </span>
            </div>
            <p className="mt-1 text-xs text-slate-500">
              Unit prices are snapshotted onto the order at checkout.
            </p>
          </div>
        </section>

        <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs lg:col-span-2">
          <h2 className="text-base font-bold text-slate-900">Order Details</h2>
          <form onSubmit={(e) => void handleSubmit(e)} className="mt-4 space-y-4">
            <div>
              <label
                htmlFor="customer-id"
                className="block text-sm font-medium text-slate-700"
              >
                Customer ID <span className="font-normal text-slate-400">(optional)</span>
              </label>
              <input
                id="customer-id"
                type="number"
                min={1}
                step={1}
                value={customerIdInput}
                onChange={(e) => setCustomerIdInput(e.target.value)}
                placeholder="e.g. 101"
                className="mt-1.5 w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm text-slate-900 placeholder:text-slate-400 focus:border-emerald-500 focus:outline-none focus:ring-2 focus:ring-emerald-500/20"
              />
              <p className="mt-1 text-xs text-slate-500">
                Optional in Phase 0 — authenticated customer identity will be added in D13
                (ADR-006).
              </p>
            </div>

            <div>
              <label
                htmlFor="idempotency-key"
                className="block text-sm font-medium text-slate-700"
              >
                Idempotency Key
              </label>
              <input
                id="idempotency-key"
                type="text"
                readOnly
                value={idempotencyKey}
                className="mt-1.5 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 py-2 font-mono text-xs text-slate-600 focus:outline-none"
              />
              <p className="mt-1 text-xs text-slate-500">
                Prevents duplicate orders or double stock reservation on retry.
              </p>
            </div>

            <button
              type="submit"
              disabled={isSubmitting}
              data-testid="place-order-button"
              className="mt-2 flex w-full items-center justify-center gap-2 rounded-xl bg-emerald-600 px-4 py-3 text-sm font-semibold text-white shadow-xs transition-colors hover:bg-emerald-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-600 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {isSubmitting ? "Reserving Stock & Placing Order..." : "Place Order"}
            </button>
          </form>
        </section>
      </div>
    </div>
  );
}
