"use client";

import { useRouter } from "next/navigation";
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
import { useAuth } from "@/context/AuthContext";
import * as storeApi from "@/lib/api/store-api";
import {
  ApiError,
  type CartResponse,
  type CatalogItem,
  type CategoryResponse,
  type ProductResponse,
} from "@/lib/api/types";

function cartStorageKeyForUser(userId: number): string {
  return `grocerflow_cart_id_${userId}`;
}

function toErrorMessage(err: unknown): ApiError {
  if (err instanceof ApiError) {
    return err;
  }
  return new ApiError({
    status: 0,
    title: "Unexpected Error",
    detail: err instanceof Error ? err.message : "An unexpected error occurred.",
  });
}

interface StoreContextValue {
  categories: CategoryResponse[];
  catalog: CatalogItem[];
  productsById: Record<number, ProductResponse>;
  catalogLoading: boolean;
  catalogError: ApiError | null;
  cart: CartResponse | null;
  cartLoading: boolean;
  cartBusy: boolean;
  cartError: ApiError | null;
  cartItemCount: number;
  isCartOpen: boolean;
  refreshCatalog: () => Promise<void>;
  refreshCart: () => Promise<void>;
  addToCart: (productId: number, quantity: number) => Promise<boolean>;
  updateCartItem: (productId: number, quantity: number) => Promise<boolean>;
  removeFromCart: (productId: number) => Promise<boolean>;
  openCart: () => void;
  closeCart: () => void;
  clearCartError: () => void;
}

const StoreContext = createContext<StoreContextValue | null>(null);

export function StoreProvider({ children }: { children: ReactNode }) {
  const router = useRouter();
  const { user, authLoading } = useAuth();

  const [categories, setCategories] = useState<CategoryResponse[]>([]);
  const [catalog, setCatalog] = useState<CatalogItem[]>([]);
  const [productsById, setProductsById] = useState<Record<number, ProductResponse>>({});
  const [catalogLoading, setCatalogLoading] = useState(true);
  const [catalogError, setCatalogError] = useState<ApiError | null>(null);

  const [cart, setCart] = useState<CartResponse | null>(null);
  const [cartLoading, setCartLoading] = useState(true);
  const [cartBusy, setCartBusy] = useState(false);
  const [cartError, setCartError] = useState<ApiError | null>(null);
  const [isCartOpen, setIsCartOpen] = useState(false);

  const catalogInitRef = useRef(false);

  const refreshCatalog = useCallback(async () => {
    setCatalogLoading(true);
    setCatalogError(null);
    try {
      const [fetchedCategories, fetchedCatalog, allProducts] = await Promise.all([
        storeApi.listCategories(),
        storeApi.listCatalogWithStock(),
        storeApi.listProducts({ includeInactive: true }),
      ]);
      const lookup: Record<number, ProductResponse> = {};
      for (const product of allProducts) {
        lookup[product.id] = product;
      }
      setCategories(fetchedCategories);
      setCatalog(fetchedCatalog);
      setProductsById(lookup);
    } catch (err) {
      setCatalogError(toErrorMessage(err));
    } finally {
      setCatalogLoading(false);
    }
  }, []);

  const refreshCart = useCallback(async () => {
    if (!user) {
      setCart(null);
      setCartError(null);
      setCartLoading(false);
      return;
    }

    const storageKey = cartStorageKeyForUser(user.id);
    const storedId =
      typeof window !== "undefined" ? window.localStorage.getItem(storageKey) : null;
    if (!storedId) {
      setCart(null);
      setCartError(null);
      setCartLoading(false);
      return;
    }

    setCartLoading(true);
    try {
      const loaded = await storeApi.getCart(storedId);
      setCart(loaded);
      setCartError(null);
    } catch (err) {
      if (err instanceof ApiError && (err.status === 404 || err.status === 403)) {
        window.localStorage.removeItem(storageKey);
        setCart(null);
        setCartError(null);
      } else {
        setCartError(toErrorMessage(err));
      }
    } finally {
      setCartLoading(false);
    }
  }, [user]);

  useEffect(() => {
    if (catalogInitRef.current) {
      return;
    }
    catalogInitRef.current = true;
    queueMicrotask(() => {
      void refreshCatalog();
    });
  }, [refreshCatalog]);

  useEffect(() => {
    if (authLoading) {
      return;
    }
    queueMicrotask(() => {
      void refreshCart();
    });
  }, [authLoading, user, refreshCart]);

  const ensureCartId = useCallback(async (): Promise<string> => {
    if (!user) {
      throw new ApiError({
        status: 401,
        title: "Authentication Required",
        detail: "Please sign in to manage your cart.",
      });
    }
    if (cart?.id && cart.customerId === user.id) {
      return cart.id;
    }
    const storageKey = cartStorageKeyForUser(user.id);
    const storedId =
      typeof window !== "undefined" ? window.localStorage.getItem(storageKey) : null;
    if (storedId) {
      try {
        const existing = await storeApi.getCart(storedId);
        setCart(existing);
        return existing.id;
      } catch (err) {
        if (err instanceof ApiError && (err.status === 404 || err.status === 403)) {
          window.localStorage.removeItem(storageKey);
        } else {
          throw err;
        }
      }
    }
    const created = await storeApi.createCart();
    if (typeof window !== "undefined") {
      window.localStorage.setItem(storageKey, created.id);
    }
    setCart(created);
    return created.id;
  }, [cart, user]);

  const addToCart = useCallback(
    async (productId: number, quantity: number): Promise<boolean> => {
      if (!user) {
        router.push("/login?next=/");
        return false;
      }
      const clampedQty = Math.max(1, Math.min(99, Math.trunc(quantity)));
      setCartBusy(true);
      setCartError(null);
      try {
        const cartId = await ensureCartId();
        const updated = await storeApi.addCartItem(cartId, productId, clampedQty);
        setCart(updated);
        return true;
      } catch (err) {
        setCartError(toErrorMessage(err));
        return false;
      } finally {
        setCartBusy(false);
      }
    },
    [ensureCartId, router, user]
  );

  const updateCartItem = useCallback(
    async (productId: number, quantity: number): Promise<boolean> => {
      if (!cart?.id || !user) {
        return false;
      }
      const clampedQty = Math.max(1, Math.min(99, Math.trunc(quantity)));
      setCartBusy(true);
      setCartError(null);
      try {
        const updated = await storeApi.updateCartItem(cart.id, productId, clampedQty);
        setCart(updated);
        return true;
      } catch (err) {
        setCartError(toErrorMessage(err));
        return false;
      } finally {
        setCartBusy(false);
      }
    },
    [cart, user]
  );

  const removeFromCart = useCallback(
    async (productId: number): Promise<boolean> => {
      if (!cart?.id || !user) {
        return false;
      }
      setCartBusy(true);
      setCartError(null);
      try {
        const updated = await storeApi.removeCartItem(cart.id, productId);
        setCart(updated);
        return true;
      } catch (err) {
        setCartError(toErrorMessage(err));
        return false;
      } finally {
        setCartBusy(false);
      }
    },
    [cart, user]
  );

  const openCart = useCallback(() => setIsCartOpen(true), []);
  const closeCart = useCallback(() => setIsCartOpen(false), []);
  const clearCartError = useCallback(() => setCartError(null), []);

  const cartItemCount = useMemo(
    () => cart?.items.reduce((sum, item) => sum + item.quantity, 0) ?? 0,
    [cart]
  );

  const value = useMemo<StoreContextValue>(
    () => ({
      categories,
      catalog,
      productsById,
      catalogLoading,
      catalogError,
      cart,
      cartLoading,
      cartBusy,
      cartError,
      cartItemCount,
      isCartOpen,
      refreshCatalog,
      refreshCart,
      addToCart,
      updateCartItem,
      removeFromCart,
      openCart,
      closeCart,
      clearCartError,
    }),
    [
      categories,
      catalog,
      productsById,
      catalogLoading,
      catalogError,
      cart,
      cartLoading,
      cartBusy,
      cartError,
      cartItemCount,
      isCartOpen,
      refreshCatalog,
      refreshCart,
      addToCart,
      updateCartItem,
      removeFromCart,
      openCart,
      closeCart,
      clearCartError,
    ]
  );

  return <StoreContext.Provider value={value}>{children}</StoreContext.Provider>;
}

export function useStore(): StoreContextValue {
  const context = useContext(StoreContext);
  if (!context) {
    throw new Error("useStore must be used within a StoreProvider");
  }
  return context;
}
