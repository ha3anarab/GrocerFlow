"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useAuth } from "@/context/AuthContext";
import { useStore } from "@/context/StoreContext";
import { formatCurrency } from "@/lib/format";

export function StoreHeader() {
  const pathname = usePathname();
  const { user, logout } = useAuth();
  const { cart, cartItemCount, openCart } = useStore();

  const isStore = pathname === "/";
  const isOrders = pathname.startsWith("/orders");
  const isLogin = pathname.startsWith("/login");

  return (
    <header className="sticky top-0 z-30 border-b border-slate-200 bg-white/95 backdrop-blur">
      <div className="mx-auto flex h-16 max-w-6xl items-center justify-between gap-4 px-4 sm:px-6">
        <div className="flex items-center gap-6">
          <Link href="/" className="flex items-center gap-2.5 text-slate-900">
            <span className="flex h-9 w-9 items-center justify-center rounded-xl bg-emerald-600 text-sm font-bold text-white shadow-sm">
              GF
            </span>
            <div className="leading-tight">
              <span className="block text-base font-bold tracking-tight">GrocerFlow</span>
              <span className="hidden text-[11px] font-medium text-slate-500 sm:block">
                Customer Store
              </span>
            </div>
          </Link>

          <nav aria-label="Primary navigation" className="flex items-center gap-1">
            <Link
              href="/"
              className={`rounded-lg px-3 py-2 text-sm font-medium transition-colors ${
                isStore
                  ? "bg-emerald-50 text-emerald-700"
                  : "text-slate-600 hover:bg-slate-100 hover:text-slate-900"
              }`}
            >
              Store
            </Link>
            <Link
              href="/orders"
              className={`rounded-lg px-3 py-2 text-sm font-medium transition-colors ${
                isOrders
                  ? "bg-emerald-50 text-emerald-700"
                  : "text-slate-600 hover:bg-slate-100 hover:text-slate-900"
              }`}
            >
              Orders
            </Link>
          </nav>
        </div>

        <div className="flex items-center gap-2.5">
          {user ? (
            <div className="flex items-center gap-2 rounded-xl border border-slate-200 bg-slate-50 px-2.5 py-1.5 sm:px-3">
              <div className="hidden text-right leading-tight sm:block">
                <p className="text-xs font-semibold text-slate-900">{user.fullName}</p>
                <p className="text-[11px] text-slate-500">@{user.username}</p>
              </div>
              <span className="hidden rounded-full bg-emerald-100 px-2 py-0.5 text-[10px] font-bold uppercase tracking-wide text-emerald-800 md:inline">
                {user.role}
              </span>
              <button
                type="button"
                onClick={logout}
                className="rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-xs font-semibold text-slate-700 hover:bg-slate-100 sm:ml-1"
              >
                Sign out
              </button>
            </div>
          ) : (
            <Link
              href="/login"
              className={`rounded-xl border px-3.5 py-2 text-sm font-semibold transition-colors ${
                isLogin
                  ? "border-emerald-200 bg-emerald-50 text-emerald-700"
                  : "border-slate-200 bg-white text-slate-700 hover:bg-slate-50"
              }`}
            >
              Sign in
            </Link>
          )}

          <button
            type="button"
            onClick={openCart}
            data-testid="open-cart-button"
            className="inline-flex items-center gap-2.5 rounded-xl bg-emerald-600 px-3.5 py-2 text-sm font-semibold text-white shadow-sm transition-colors hover:bg-emerald-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-600"
          >
            <svg
              aria-hidden="true"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              strokeLinecap="round"
              strokeLinejoin="round"
              className="h-4 w-4"
            >
              <circle cx="9" cy="21" r="1" />
              <circle cx="20" cy="21" r="1" />
              <path d="M1 1h4l2.68 13.39a2 2 0 0 0 2 1.61h9.72a2 2 0 0 0 2-1.61L23 6H6" />
            </svg>
            <span>Cart</span>
            <span
              data-testid="cart-badge-count"
              className="inline-flex min-w-5 items-center justify-center rounded-full bg-white/20 px-1.5 py-0.5 text-xs font-bold tabular-nums"
            >
              {cartItemCount}
            </span>
            {cart && cart.items.length > 0 ? (
              <span className="hidden border-l border-white/25 pl-2.5 text-xs font-medium tabular-nums sm:inline">
                {formatCurrency(cart.subtotal)}
              </span>
            ) : null}
          </button>
        </div>
      </div>
    </header>
  );
}
