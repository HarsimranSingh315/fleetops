"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";

/** A navigation link that marks the current page for screen readers (aria-current) and visually. */
export function NavLink({ href, children }: { href: string; children: React.ReactNode }) {
  const pathname = usePathname();
  const current = pathname === href || pathname.startsWith(`${href}/`);
  return (
    <Link href={href} aria-current={current ? "page" : undefined} className="nav-link">
      {children}
    </Link>
  );
}
