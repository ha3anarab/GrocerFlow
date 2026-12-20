import type { OrderStatus } from "@/lib/api/types";

const STATUS_STYLES: Record<OrderStatus, string> = {
  CONFIRMED: "bg-emerald-50 text-emerald-700 ring-1 ring-inset ring-emerald-600/20",
  PENDING: "bg-amber-50 text-amber-700 ring-1 ring-inset ring-amber-600/20",
  CANCELLED: "bg-rose-50 text-rose-700 ring-1 ring-inset ring-rose-600/20",
};

export function StatusBadge({ status }: { status: OrderStatus }) {
  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-xs font-semibold tracking-wide ${STATUS_STYLES[status]}`}
    >
      <span
        className={`h-1.5 w-1.5 rounded-full ${
          status === "CONFIRMED"
            ? "bg-emerald-500"
            : status === "PENDING"
              ? "bg-amber-500"
              : "bg-rose-500"
        }`}
      />
      {status}
    </span>
  );
}
