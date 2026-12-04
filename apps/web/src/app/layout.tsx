import type { Metadata } from "next";
import Link from "next/link";
import "./globals.css";

export const metadata: Metadata = {
  title: "FleetOps",
  description: "Transportation management for Canada–US carriers (working name)",
};

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return (
    <html lang="en-CA">
      <body className="min-h-screen font-sans antialiased">
        <a
          href="#main"
          className="sr-only focus:not-sr-only focus:absolute focus:left-4 focus:top-4 focus:rounded focus:bg-surface focus:px-3 focus:py-2"
        >
          Skip to content
        </a>
        <header className="border-b border-rule bg-surface">
          <div className="mx-auto flex max-w-5xl items-center justify-between px-4 py-3 sm:px-8">
            <span className="text-lg font-semibold tracking-tight text-brand">FleetOps</span>
            <nav aria-label="Main">
              <ul className="flex gap-6 text-sm">
                <li>
                  <Link href="/" aria-current="page" className="font-medium text-ink underline underline-offset-4">
                    System status
                  </Link>
                </li>
              </ul>
            </nav>
          </div>
        </header>
        <main id="main" className="mx-auto max-w-5xl px-4 py-10 sm:px-8">
          {children}
        </main>
        <footer className="mx-auto max-w-5xl px-4 pb-10 text-xs text-muted sm:px-8">
          FleetOps is a working name. Platform foundation (v0.1) — no customer data.
        </footer>
      </body>
    </html>
  );
}
