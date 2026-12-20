"use client";

import { useState } from "react";
import type { CatalogItem } from "@/lib/api/types";
import { formatCurrency } from "@/lib/format";

interface ProductCardProps {
  product: CatalogItem;
  inCartQuantity: number;
  busy: boolean;
  onAddToCart: (productId: number, quantity: number) => Promise<boolean>;
}

export function ProductCard({
  product,
  inCartQuantity,
  busy,
  onAddToCart,
}: ProductCardProps) {
  const [quantity, setQuantity] = useState(1);
  const [justAdded, setJustAdded] = useState(false);

  const outOfStock = !product.stockInitialized || product.quantityOnHand === 0;
  const lowStock = product.stockInitialized && product.quantityOnHand > 0 && product.quantityOnHand <= 5;
  const maxAddable = Math.max(0, 99 - inCartQuantity);
  const atCartCap = maxAddable === 0;

  async function handleAdd() {
    if (outOfStock || atCartCap || busy) {
      return;
    }
    const qtyToAdd = Math.max(1, Math.min(maxAddable, quantity));
    const ok = await onAddToCart(product.id, qtyToAdd);
    if (ok) {
      setJustAdded(true);
      setQuantity(1);
      window.setTimeout(() => setJustAdded(false), 1200);
    }
  }

  return (
    <article
      data-testid={`product-card-${product.sku}`}
      className="flex h-full flex-col rounded-2xl border border-slate-200 bg-white p-5 shadow-xs transition-shadow hover:shadow-md"
    >
      <div className="flex items-start justify-between gap-2">
        <span className="inline-flex items-center rounded-full bg-slate-100 px-2.5 py-0.5 text-xs font-medium text-slate-700">
          {product.categoryName}
        </span>

        {outOfStock ? (
          <span className="inline-flex items-center rounded-full bg-rose-50 px-2.5 py-0.5 text-xs font-semibold text-rose-700 ring-1 ring-inset ring-rose-600/20">
            Out of Stock
          </span>
        ) : lowStock ? (
          <span className="inline-flex items-center rounded-full bg-amber-50 px-2.5 py-0.5 text-xs font-semibold text-amber-700 ring-1 ring-inset ring-amber-600/20">
            Low Stock · {product.quantityOnHand} left
          </span>
        ) : (
          <span className="inline-flex items-center rounded-full bg-emerald-50 px-2.5 py-0.5 text-xs font-semibold text-emerald-700 ring-1 ring-inset ring-emerald-600/20">
            In Stock · {product.quantityOnHand}
          </span>
        )}
      </div>

      <div className="mt-3 flex-1">
        <p className="font-mono text-[11px] font-medium text-slate-400">{product.sku}</p>
        <h2 className="mt-1 text-base font-semibold leading-snug text-slate-900">
          {product.name}
        </h2>
        <p className="mt-1.5 text-sm leading-relaxed text-slate-600">
          {product.description ?? "Freshly stocked grocery item."}
        </p>
      </div>

      <div className="mt-5 border-t border-slate-100 pt-4">
        <div className="flex items-baseline justify-between gap-2">
          <span className="text-xl font-bold tracking-tight text-slate-900 tabular-nums">
            {formatCurrency(product.unitPrice)}
          </span>
          {inCartQuantity > 0 ? (
            <span className="text-xs font-semibold text-emerald-700 tabular-nums">
              {inCartQuantity} in cart
            </span>
          ) : null}
        </div>

        <div className="mt-3 flex items-center gap-2">
          <div className="flex items-center rounded-xl border border-slate-200 bg-slate-50">
            <button
              type="button"
              disabled={outOfStock || atCartCap || quantity <= 1}
              onClick={() => setQuantity((q) => Math.max(1, q - 1))}
              aria-label={`Decrease quantity for ${product.name}`}
              className="px-2.5 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-200/70 disabled:cursor-not-allowed disabled:opacity-40 rounded-l-xl"
            >
              −
            </button>
            <input
              type="number"
              min={1}
              max={Math.max(1, maxAddable)}
              value={quantity}
              disabled={outOfStock || atCartCap}
              onChange={(e) => {
                const parsed = Number.parseInt(e.target.value, 10);
                if (Number.isNaN(parsed)) {
                  setQuantity(1);
                } else {
                  setQuantity(Math.max(1, Math.min(Math.max(1, maxAddable), parsed)));
                }
              }}
              aria-label={`Quantity for ${product.name}`}
              className="w-12 bg-transparent text-center text-sm font-semibold text-slate-900 tabular-nums focus:outline-none disabled:opacity-40"
            />
            <button
              type="button"
              disabled={outOfStock || atCartCap || quantity >= maxAddable}
              onClick={() => setQuantity((q) => Math.min(maxAddable, q + 1))}
              aria-label={`Increase quantity for ${product.name}`}
              className="px-2.5 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-200/70 disabled:cursor-not-allowed disabled:opacity-40 rounded-r-xl"
            >
              +
            </button>
          </div>

          <button
            type="button"
            disabled={outOfStock || atCartCap || busy}
            onClick={() => void handleAdd()}
            className={`flex-1 rounded-xl px-3.5 py-2 text-sm font-semibold transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-600 disabled:cursor-not-allowed disabled:bg-slate-200 disabled:text-slate-500 ${
              justAdded
                ? "bg-emerald-700 text-white"
                : "bg-emerald-600 text-white hover:bg-emerald-700"
            }`}
          >
            {outOfStock
              ? "Unavailable"
              : atCartCap
                ? "Max 99 in Cart"
                : justAdded
                  ? "Added"
                  : "Add to Cart"}
          </button>
        </div>
      </div>
    </article>
  );
}
