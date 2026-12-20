import type { Metadata } from "next";
import { Suspense } from "react";
import { Geist, Geist_Mono } from "next/font/google";
import "./globals.css";
import { AuthProvider } from "@/context/AuthContext";
import { StoreProvider } from "@/context/StoreContext";
import { StoreHeader } from "@/components/StoreHeader";
import { CartDrawer } from "@/components/CartDrawer";

const geistSans = Geist({
  variable: "--font-geist-sans",
  subsets: ["latin"],
});

const geistMono = Geist_Mono({
  variable: "--font-geist-mono",
  subsets: ["latin"],
});

export const metadata: Metadata = {
  title: "GrocerFlow — Fresh Grocery Store",
  description:
    "Browse fresh groceries, build your cart, and place orders with atomic stock reservation.",
};

export default function RootLayout({ children }: LayoutProps<"/">) {
  return (
    <html
      lang="en"
      className={`${geistSans.variable} ${geistMono.variable} h-full antialiased`}
    >
      <body className="min-h-full flex flex-col bg-slate-50 text-slate-900">
        <AuthProvider>
          <StoreProvider>
            <Suspense
              fallback={
                <header className="sticky top-0 z-30 h-16 border-b border-slate-200 bg-white/95 backdrop-blur" />
              }
            >
              <StoreHeader />
            </Suspense>
            <CartDrawer />
            <main className="mx-auto w-full max-w-6xl flex-1 px-4 py-8 sm:px-6">
              {children}
            </main>
            <footer className="border-t border-slate-200 bg-white">
              <div className="mx-auto flex max-w-6xl flex-col items-center justify-between gap-2 px-4 py-5 text-xs text-slate-500 sm:flex-row sm:px-6">
                <p>GrocerFlow · End-to-End Grocery Fulfillment Platform (Phase 0)</p>
                <p>Atomic stock reservation · Spring Boot + PostgreSQL + Next.js</p>
              </div>
            </footer>
          </StoreProvider>
        </AuthProvider>
      </body>
    </html>
  );
}
