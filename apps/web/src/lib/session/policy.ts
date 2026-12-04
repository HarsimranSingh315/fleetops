/**
 * Session lifetimes approved by the founder on 4 Dec 2026 (identity plan 10.1, ADR-0005 decision 11).
 * A person holding a privileged role in any organization gets the stricter limits (strictest wins).
 */
export const PRIVILEGED_ROLES: readonly string[] = ["owner", "admin", "accounting", "manager"];

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

export const STANDARD_LIMITS = { idleMs: 8 * HOUR, absoluteMs: 7 * DAY } as const;
export const PRIVILEGED_LIMITS = { idleMs: 30 * MINUTE, absoluteMs: 12 * HOUR } as const;

export type Limits = { idleMs: number; absoluteMs: number };

export function limitsFor(privileged: boolean): Limits {
  return privileged ? PRIVILEGED_LIMITS : STANDARD_LIMITS;
}

export function isPrivileged(roles: readonly string[]): boolean {
  return roles.some((role) => PRIVILEGED_ROLES.includes(role));
}

/** True when the session must end: too long idle, or past its absolute lifetime. */
export function isExpired(createdAt: Date, lastActiveAt: Date, privileged: boolean, now: Date): boolean {
  const { idleMs, absoluteMs } = limitsFor(privileged);
  return now.getTime() - lastActiveAt.getTime() >= idleMs || now.getTime() - createdAt.getTime() >= absoluteMs;
}

/** When the row may be deleted by cleanup: the earlier of the idle and absolute limits. */
export function expiresAt(createdAt: Date, lastActiveAt: Date, privileged: boolean): Date {
  const { idleMs, absoluteMs } = limitsFor(privileged);
  return new Date(Math.min(lastActiveAt.getTime() + idleMs, createdAt.getTime() + absoluteMs));
}
