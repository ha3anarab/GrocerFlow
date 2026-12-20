"use client";

import { useMemo, useState } from "react";
import { useStore } from "@/context/StoreContext";
import { ProductCard } from "@/components/ProductCard";
import { ErrorBanner } from "@/components/ErrorBanner";

export default function StorePage() {
  const {
    categories,
    catalog,
    catalogLoading,
    catalogError,
    cart,
    cartBusy,
    cartError,
    refreshCatalog,
    addToCart,
    clearCartError,
  } = useStore();

  const [selectedCategoryId, setSelectedCategoryId] = useState<number | null>(null);
  const [searchQuery, setSearchQuery] = useState("");

  const inCartByProductId = useMemo(() => {
    const map: Record<number, number> = {};
    for (const item of cart?.items ?? []) {
      map[item.productId] = item.quantity;
    }
    return map;
  }, [cart]);

  const filteredCatalog = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return catalog.filter((item) => {
      if (selectedCategoryId !== null && item.categoryId !== selectedCategoryId) {
        return false;
      }
      if (!q) {
        return true;
      }
      return (
        item.name.toLowerCase().includes(q) ||
        item.sku.toLowerCase().includes(q) ||
        (item.description?.toLowerCase().includes(q) ?? false)
      );
    });
  }, [catalog, selectedCategoryId, searchQuery]);

  return (
    <div className="space-y-6">
      <section className="flex flex-col justify-between gap-4 rounded-2xl border border-slate-200 bg-white p-6 shadow-xs sm:flex-row sm:items-end">
        <div>
          <p className="text-xs font-semibold uppercase tracking-wider text-emerald-700">
            Live Catalog &amp; Inventory
          </p>
          <h1 className="mt-1 text-2xl font-bold tracking-tight text-slate-900 sm:text-3xl">
            Fresh Groceries, Real Stock
          </h1>
          <p className="mt-1.5 max-w-xl text-sm text-slate-600">
            Browse available items, add them to your cart, and place an order backed by atomic
            PostgreSQL stock reservation.
          </p>
        </div>

        <button
          type="button"
          onClick={() => void refreshCatalog()}
          disabled={catalogLoading}
          className="inline-flex shrink-0 items-center justify-center gap-2 rounded-xl border border-slate-200 bg-white px-4 py-2 text-sm font-semibold text-slate-700 shadow-xs transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50"
        >
          <svg
            aria-hidden="true"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            strokeWidth="2"
            strokeLinecap="round"
            strokeLinejoin="round"
            className={`h-4 w-4 ${catalogLoading ? "animate-spin" : ""}`}
          >
            <path d="M21 12a9 9 0 1 1-2.64-6.36" />
            <path d="M21 3v6h-6" />
          </svg>
          Refresh Stock
        </button>
      </section>

      {catalogError ? (
        <ErrorBanner
          error={catalogError}
          action={{ label: "Retry", onClick: () => void refreshCatalog() }}
        />
      ) : null}

      {cartError ? <ErrorBanner error={cartError} onDismiss={clearCartError} /> : null}

      <section className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div className="flex flex-wrap items-center gap-2" role="group" aria-label="Filter by category">
          <button
            type="button"
            onClick={() => setSelectedCategoryId(null)}
            className={`rounded-full px-3.5 py-1.5 text-sm font-medium transition-colors ${
              selectedCategoryId === null
                ? "bg-slate-900 text-white"
                : "border border-slate-200 bg-white text-slate-700 hover:bg-slate-100"
            }`}
          >
            All ({catalog.length})
          </button>
          {categories.map((category) => {
            const count = catalog.filter((item) => item.categoryId === category.id).length;
            const active = selectedCategoryId === category.id;
            return (
              <button
                key={category.id}
                type="button"
                onClick={() => setSelectedCategoryId(category.id)}
                className={`rounded-full px-3.5 py-1.5 text-sm font-medium transition-colors ${
                  active
                    ? "bg-emerald-600 text-white"
                    : "border border-slate-200 bg-white text-slate-700 hover:bg-slate-100"
                }`}
              >
                {category.name} ({count})
              </button>
            );
          })}
        </div>

        <div className="relative w-full sm:w-72">
          <svg
            aria-hidden="true"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            strokeWidth="2"
            className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-slate-400"
          >
            <circle cx="11" cy="11" r="8" />
            <path d="m21 21-4.3-4.3" />
          </svg>
          <input
            type="search"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Search by name or SKU..."
            aria-label="Search products"
            className="w-full rounded-xl border border-slate-200 bg-white py-2 pr-3 pl-9 text-sm text-slate-900 placeholder:text-slate-400 shadow-xs focus:border-emerald-500 focus:outline-none focus:ring-2 focus:ring-emerald-500/20"
          />
        </div>
      </section>

      {catalogLoading && catalog.length === 0 ? (
        <div className="grid grid-cols-1 gap-5 sm:grid-cols-2 lg:grid-cols-3">
          {[1, 2, 3, 4].map((skeleton) => (
            <div
              key={skeleton}
              className="h-64 animate-pulse rounded-2xl border border-slate-200 bg-white p-5"
            >
              <div className="flex justify-between">
                <div className="h-5 w-20 rounded-full bg-slate-200" />
                <div className="h-5 w-24 rounded-full bg-slate-200" />
              </div>
              <div className="mt-5 h-3 w-24 rounded bg-slate-100" />
              <div className="mt-2 h-5 w-3/4 rounded bg-slate-200" />
              <div className="mt-2 h-4 w-full rounded bg-slate-100" />
              <div className="mt-14 h-10 w-full rounded-xl bg-slate-200" />
            </div>
          ))}
        </div>
      ) : filteredCatalog.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-slate-300 bg-white px-6 py-16 text-center">
          <p className="text-base font-semibold text-slate-900">No matching products found</p>
          <p className="mt-1 text-sm text-slate-500">
            {catalog.length === 0
              ? "No active products were returned by the backend catalog."
              : "Try clearing your search query or switching to All categories."}
          </p>
          {selectedCategoryId !== null || searchQuery.trim() !== "" ? (
            <button
              type="button"
              onClick={() => {
                setSelectedCategoryId(null);
                setSearchQuery("");
              }}
              className="mt-4 rounded-xl bg-slate-900 px-4 py-2 text-sm font-semibold text-white hover:bg-slate-800"
            >
              Reset Filters
            </button>
          ) : null}
        </div>
      ) : (
        <div className="grid grid-cols-1 gap-5 sm:grid-cols-2 lg:grid-cols-3">
          {filteredCatalog.map((item) => (
            <ProductCard
              key={item.id}
              product={item}
              inCartQuantity={inCartByProductId[item.id] ?? 0}
              busy={cartBusy}
              onAddToCart={addToCart}
            />
          ))}
        </div>
      )}
    </div>
  );
}
