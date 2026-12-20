export type UserRole = "CUSTOMER" | "ADMIN";

export interface UserResponse {
  id: number;
  email: string;
  username: string;
  fullName: string;
  role: UserRole;
  createdAt: string;
}

export interface AuthResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  user: UserResponse;
}

export interface RegisterPayload {
  email: string;
  username: string;
  password: string;
  fullName: string;
}

export interface LoginPayload {
  identifier: string;
  password: string;
}

export interface CategoryResponse {
  id: number;
  name: string;
  description: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface ProductResponse {
  id: number;
  categoryId: number;
  categoryName: string;
  sku: string;
  name: string;
  description: string | null;
  unitPrice: number;
  active: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface StockResponse {
  id: number;
  productId: number;
  quantityOnHand: number;
  version: number;
  updatedAt: string;
}

export interface CatalogItem extends ProductResponse {
  quantityOnHand: number;
  stockInitialized: boolean;
}

export interface CartItemResponse {
  id: number;
  productId: number;
  quantity: number;
  unitPrice: number;
  lineTotal: number;
  addedAt: string;
}

export interface CartResponse {
  id: string;
  customerId: number | null;
  items: CartItemResponse[];
  subtotal: number;
  createdAt: string;
  updatedAt: string;
}

export type OrderStatus = "PENDING" | "CONFIRMED" | "CANCELLED";

export interface OrderItemResponse {
  id: number;
  productId: number;
  quantity: number;
  unitPrice: number;
  lineTotal: number;
}

export interface OrderStatusHistoryResponse {
  id: number;
  status: OrderStatus;
  reason: string | null;
  occurredAt: string;
}

export interface OrderResponse {
  id: string;
  idempotencyKey: string;
  customerId: number | null;
  status: OrderStatus;
  totalAmount: number;
  placedAt: string | null;
  createdAt: string;
  items: OrderItemResponse[];
  statusHistory: OrderStatusHistoryResponse[];
}

export interface PlaceOrderResult {
  order: OrderResponse;
  replayed: boolean;
}

export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  fields?: Record<string, string>;
}

export class ApiError extends Error {
  readonly status: number;
  readonly title: string;
  readonly detail: string;
  readonly fields?: Record<string, string>;

  constructor(params: {
    status: number;
    title: string;
    detail: string;
    fields?: Record<string, string>;
  }) {
    super(params.detail || params.title);
    this.name = "ApiError";
    this.status = params.status;
    this.title = params.title;
    this.detail = params.detail;
    this.fields = params.fields;
  }
}
