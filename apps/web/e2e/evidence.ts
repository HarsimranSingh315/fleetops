import { mkdirSync } from "node:fs";
import path from "node:path";

/**
 * Visual evidence for frontend reviews (PB-01). Screenshots go to one fixed folder with fixed names, outside
 * Playwright's per-test output, so CI can check and upload them as the frontend-visual-evidence artifact.
 * Every name written here must be listed in e2e/visual-evidence.txt (CI fails when a listed file is missing).
 */
export function evidencePath(name: string): string {
  const dir = process.env.E2E_EVIDENCE_DIR ?? path.join("test-results", "visual-evidence");
  mkdirSync(dir, { recursive: true });
  return path.join(dir, name);
}
