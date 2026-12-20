import { apiFetch } from "./client";
import {
  ApiError,
  type AuthResponse,
  type CartResponse,
  type CatalogItem,
  type CategoryResponse,
  type LoginPayload,
  type OrderResponse,
  type OrderStatus,
  type PlaceOrderResult,
  type ProductResponse,
  type RegisterPayload,
  type StockResponse,
  type UserResponse,
} from "./types";

const BASE = "/api/v1";

export async function register(payload: RegisterPayload): Promise<AuthResponse> {
  const { data } = await apiFetch<AuthResponse>(`${BASE}/auth/register`, {
    method: "POST",
    body: JSON.stringify(payload),
  });
  return data;
}

export async function login(payload: LoginPayload): Promise<AuthResponse> {
  const { data } = await apiFetch<AuthResponse>(`${BASE}/auth/login`, {
    method: "POST",
    body: JSON.stringify(payload),
  });
  return data;
}

export async function getCurrentUser(): Promise<UserResponse> {
  const { data } = await apiFetch<UserResponse>(`${BASE}/auth/me`);
  return data;
}

export async function listCategories(): Promise<CategoryResponse[]> {
  const { data } = await apiFetch<CategoryResponse[]>(`${BASE}/categories`);
  return data;
}

export async function listProducts(options?: {
  categoryId?: number;
  includeInactive?: boolean;
}): Promise<ProductResponse[]> {
  const params = new URLSearchParams();
  if (options?.categoryId !== undefined) {
    params.set("categoryId", String(options.categoryId));
  }
  if (options?.includeInactive) {
    params.set("includeInactive", "true");
  }
  const query = params.toString();
  const url = query ? `${BASE}/products?${query}` : `${BASE}/products`;
  const { data } = await apiFetch<ProductResponse[]>(url);
  return data;
}

export async function getStock(productId: number): Promise<StockResponse | null> {
  try {
    const { data } = await apiFetch<StockResponse>(`${BASE}/inventory/${productId}`);
    return data;
  } catch (err) {
    if (err instanceof ApiError && err.status === 404) {
      return null;
    }
    throw err;
  }
}

export async function listCatalogWithStock(categoryId?: number): Promise<CatalogItem[]> {
  const products = await listProducts({ categoryId, includeInactive: false });
  const items = await Promise.all(
    products.map(async (product): Promise<CatalogItem> => {
      const stock = await getStock(product.id);
      return {
        ...product,
        quantityOnHand: stock?.quantityOnHand ?? 0,
        stockInitialized: stock !== null,
      };
    })
  );
  return items;
}

export async function createCart(): Promise<CartResponse> {
  const { data } = await apiFetch<CartResponse>(`${BASE}/carts`, {
    method: "POST",
  });
  return data;
}

export async function getCart(cartId: string): Promise<CartResponse> {
  const { data } = await apiFetch<CartResponse>(`${BASE}/carts/${encodeURIComponent(cartId)}`);
  return data;
}

export async function addCartItem(
  cartId: string,
  productId: number,
  quantity: number
): Promise<CartResponse> {
  const { data } = await apiFetch<CartResponse>(
    `${BASE}/carts/${encodeURIComponent(cartId)}/items`,
    {
      method: "POST",
      body: JSON.stringify({ productId, quantity }),
    }
  );
  return data;
}

export async function updateCartItem(
  cartId: string,
  productId: number,
  quantity: number
): Promise<CartResponse> {
  const { data } = await apiFetch<CartResponse>(
    `${BASE}/carts/${encodeURIComponent(cartId)}/items/${productId}`,
    {
      method: "PUT",
      body: JSON.stringify({ quantity }),
    }
  );
  return data;
}

export async function removeCartItem(
  cartId: string,
  productId: number
): Promise<CartResponse> {
  const { data } = await apiFetch<CartResponse>(
    `${BASE}/carts/${encodeURIComponent(cartId)}/items/${productId}`,
    {
      method: "DELETE",
    }
  );
  return data;
}

export async function placeOrder(payload: {
  cartId: string;
  idempotencyKey: string;
}): Promise<PlaceOrderResult> {
  const { data, status } = await apiFetch<OrderResponse>(`${BASE}/orders`, {
    method: "POST",
    body: JSON.stringify({
      cartId: payload.cartId,
      idempotencyKey: payload.idempotencyKey,
    }),
  });

  return {
    order: data,
    replayed: status === 200,
  };
}

export async function listOrders(params?: {
  status?: OrderStatus;
  customerId?: number;
}): Promise<OrderResponse[]> {
  const query = new URLSearchParams();
  if (params?.status) {
    query.set("status", params.status);
  }
  if (params?.customerId !== undefined) {
    query.set("customerId", String(params.customerId));
  }
  const qs = query.toString();
  const url = qs ? `${BASE}/orders?${qs}` : `${BASE}/orders`;
  const { data } = await apiFetch<OrderResponse[]>(url);
  return data;
}

export async function getOrder(orderId: string): Promise<OrderResponse> {
  const { data } = await apiFetch<OrderResponse>(`${BASE}/orders/${encodeURIComponent(orderId)}`);
  return data;
}
