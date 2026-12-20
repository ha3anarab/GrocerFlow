"use client";

import Link from "next/link";
import { useAuth } from "@/context/AuthContext";
import { useStore } from "@/context/StoreContext";
import { formatCurrency } from "@/lib/format";
import { ErrorBanner } from "./ErrorBanner";

export function CartDrawer() {
  const { user } = useAuth();
  const {
    cart,
    productsById,
    cartBusy,
    cartError,
    isCartOpen,
    closeCart,
    updateCartItem,
    removeFromCart,
    clearCartError,
  } = useStore();

  if (!isCartOpen) {
    return null;
  }

  const items = cart?.items ?? [];

  return (
    <div className="fixed inset-0 z-50 flex justify-end" role="dialog" aria-modal="true" aria-label="Shopping cart">
      <button
        type="button"
        aria-label="Close cart overlay"
        onClick={closeCart}
        className="fixed inset-0 bg-slate-900/40 backdrop-blur-[1px]"
      />

      <aside className="relative z-10 flex h-full w-full max-w-md flex-col bg-white shadow-2xl">
        <div className="flex items-center justify-between border-b border-slate-200 px-5 py-4">
          <div>
            <h2 className="text-lg font-bold text-slate-900">Your Cart</h2>
            {cart ? (
              <p className="font-mono text-[11px] text-slate-400">
                Cart ID: {cart.id.slice(0, 8)}…
              </p>
            ) : null}
          </div>
          <button
            type="button"
            onClick={closeCart}
            aria-label="Close cart"
            className="rounded-lg p-2 text-slate-500 hover:bg-slate-100 hover:text-slate-900"
          >
            <svg
              aria-hidden="true"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              className="h-5 w-5"
            >
              <path d="M18 6 6 18M6 6l12 12" />
            </svg>
          </button>
        </div>

        <div className="flex-1 overflow-y-auto px-5 py-4">
          {cartError ? (
            <div className="mb-4">
              <ErrorBanner error={cartError} onDismiss={clearCartError} />
            </div>
          ) : null}

          {!user ? (
            <div className="flex h-full flex-col items-center justify-center py-12 text-center">
              <div className="flex h-12 w-12 items-center justify-center rounded-full bg-slate-100 text-slate-400">
                <svg
                  aria-hidden="true"
                  viewBox="0 0 24 24"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.75"
                  className="h-6 w-6"
                >
                  <circle cx="9" cy="21" r="1" />
                  <circle cx="20" cy="21" r="1" />
                  <path d="M1 1h4l2.68 13.39a2 2 0 0 0 2 1.61h9.72a2 2 0 0 0 2-1.61L23 6H6" />
                </svg>
              </div>
              <p className="mt-3 text-sm font-semibold text-slate-900">Sign in to build your cart</p>
              <p className="mt-1 max-w-xs text-xs text-slate-500">
                Your shopping cart is linked to your authenticated customer account.
              </p>
              <Link
                href="/login?next=/"
                onClick={closeCart}
                className="mt-5 rounded-xl bg-emerald-600 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-700"
              >
                Sign in
              </Link>
            </div>
          ) : items.length === 0 ? (
            <div className="flex h-full flex-col items-center justify-center py-12 text-center">
              <div className="flex h-12 w-12 items-center justify-center rounded-full bg-slate-100 text-slate-400">
                <svg
                  aria-hidden="true"
                  viewBox="0 0 24 24"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.75"
                  className="h-6 w-6"
                >
                  <circle cx="9" cy="21" r="1" />
                  <circle cx="20" cy="21" r="1" />
                  <path d="M1 1h4l2.68 13.39a2 2 0 0 0 2 1.61h9.72a2 2 0 0 0 2-1.61L23 6H6" />
                </svg>
              </div>
              <p className="mt-3 text-sm font-semibold text-slate-900">Your cart is empty</p>
              <p className="mt-1 max-w-xs text-xs text-slate-500">
                Browse the store and add groceries to start your order.
              </p>
              <button
                type="button"
                onClick={closeCart}
                className="mt-5 rounded-xl bg-emerald-600 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-700"
              >
                Browse Products
              </button>
            </div>
          ) : (
            <ul className="divide-y divide-slate-100">
              {items.map((item) => {
                const product = productsById[item.productId];
                const title = product?.name ?? `Product #${item.productId}`;
                return (
                  <li key={item.id} className="py-4 first:pt-0">
                    <div className="flex items-start justify-between gap-3">
                      <div className="min-w-0">
                        <p className="text-sm font-semibold text-slate-900">{title}</p>
                        <p className="mt-0.5 text-xs text-slate-500 tabular-nums">
                          {product?.sku ? (
                            <span className="mr-2 font-mono text-slate-400">{product.sku}</span>
                          ) : null}
                          {formatCurrency(item.unitPrice)} each
                        </p>
                      </div>
                      <p className="text-sm font-semibold text-slate-900 tabular-nums">
                        {formatCurrency(item.lineTotal)}
                      </p>
                    </div>

                    <div className="mt-3 flex items-center justify-between gap-3">
                      <div className="flex items-center rounded-lg border border-slate-200 bg-slate-50">
                        <button
                          type="button"
                          disabled={cartBusy || item.quantity <= 1}
                          onClick={() => void updateCartItem(item.productId, item.quantity - 1)}
                          aria-label={`Decrease quantity for ${title}`}
                          className="px-2.5 py-1 text-sm font-semibold text-slate-700 hover:bg-slate-200/70 disabled:cursor-not-allowed disabled:opacity-40 rounded-l-lg"
                        >
                          −
                        </button>
                        <span className="min-w-8 text-center text-sm font-semibold text-slate-900 tabular-nums">
                          {item.quantity}
                        </span>
                        <button
                          type="button"
                          disabled={cartBusy || item.quantity >= 99}
                          onClick={() => void updateCartItem(item.productId, item.quantity + 1)}
                          aria-label={`Increase quantity for ${title}`}
                          className="px-2.5 py-1 text-sm font-semibold text-slate-700 hover:bg-slate-200/70 disabled:cursor-not-allowed disabled:opacity-40 rounded-r-lg"
                        >
                          +
                        </button>
                      </div>

                      <button
                        type="button"
                        disabled={cartBusy}
                        onClick={() => void removeFromCart(item.productId)}
                        className="text-xs font-medium text-rose-600 hover:text-rose-700 disabled:opacity-40"
                      >
                        Remove
                      </button>
                    </div>
                  </li>
                );
              })}
            </ul>
          )}
        </div>

        {items.length > 0 && cart ? (
          <div className="border-t border-slate-200 bg-slate-50 px-5 py-4">
            <div className="flex items-center justify-between text-sm">
              <span className="font-medium text-slate-600">Subtotal</span>
              <span className="text-lg font-bold text-slate-900 tabular-nums">
                {formatCurrency(cart.subtotal)}
              </span>
            </div>
            <p className="mt-1 text-xs text-slate-500">
              Stock is reserved atomically when you submit your order.
            </p>
            <Link
              href="/checkout"
              onClick={closeCart}
              className="mt-4 flex w-full items-center justify-center rounded-xl bg-emerald-600 px-4 py-2.5 text-sm font-semibold text-white shadow-xs transition-colors hover:bg-emerald-700"
            >
              Proceed to Checkout
            </Link>
          </div>
        ) : null}
      </aside>
    </div>
  );
}
