import "server-only";

/**
 * Server-side access to the FleetOps API (ADR-014). This module never runs in the browser, so the
 * API address and, later, session tokens stay on the server. Pages and route handlers call these
 * functions; client components never call the API directly.
 */

const DEFAULT_API_URL = "http://localhost:8080";
const TIMEOUT_MS = 2000;

export type Health = "up" | "down" | "unknown";

export interface SystemStatus {
  api: Health;
  database: Health;
  checkedAt: string;
}

export function apiBaseUrl(): string {
  const raw = process.env.FLEETOPS_API_URL ?? DEFAULT_API_URL;
  const url = new URL(raw);
  if (url.protocol !== "http:" && url.protocol !== "https:") {
    throw new Error("FLEETOPS_API_URL must be an http or https URL");
  }
  return url.origin;
}

interface ActuatorHealth {
  status?: string;
  components?: { db?: { status?: string } };
}

function toHealth(status: string | undefined): Health {
  if (status === "UP") return "up";
  if (status === undefined) return "unknown";
  return "down";
}

export async function getSystemStatus(): Promise<SystemStatus> {
  const checkedAt = new Date().toISOString();
  try {
    const response = await fetch(`${apiBaseUrl()}/actuator/health`, {
      cache: "no-store",
      signal: AbortSignal.timeout(TIMEOUT_MS),
      headers: { accept: "application/json" },
    });
    // Spring returns 503 with a body when a component is down, so read the body either way.
    const body = (await response.json().catch(() => ({}))) as ActuatorHealth;
    return {
      api: "up",
      database: toHealth(body.components?.db?.status),
      checkedAt,
    };
  } catch {
    return { api: "down", database: "unknown", checkedAt };
  }
}
