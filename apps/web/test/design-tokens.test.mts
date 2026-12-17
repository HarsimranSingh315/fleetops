// UX-02 (#94, PB-01): the Dispatch Desk tokens in globals.css meet WCAG 2.2 AA contrast. Calculated with the
// WCAG relative-luminance formula, so a later colour change that breaks contrast fails here.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { describe, it } from "node:test";

const css = readFileSync(new URL("../src/app/globals.css", import.meta.url), "utf8");
const theme = css.slice(css.indexOf("@theme {"), css.indexOf("}", css.indexOf("@theme {")));
const token = (name: string): string => {
  const match = theme.match(new RegExp(`--color-${name}:\\s*(#[0-9a-fA-F]{6})`));
  assert.ok(match, `token --color-${name} is defined`);
  return match[1];
};
const luminance = (hex: string) => {
  const [r, g, b] = [1, 3, 5].map((i) => {
    const c = parseInt(hex.slice(i, i + 2), 16) / 255;
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
};
const contrast = (a: string, b: string) => {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
};
const atLeast = (a: string, b: string, min: number, what: string) =>
  assert.ok(contrast(a, b) >= min, `${what}: ${a} on ${b} is ${contrast(a, b).toFixed(2)}:1, needs ${min}:1`);

describe("design tokens", () => {
  it("UX02_textTokensMeetAaContrast", () => {
    for (const bg of ["surface", "paper", "select"]) {
      atLeast(token("ink"), token(bg), 4.5, `ink on ${bg}`);
      atLeast(token("muted"), token(bg), 4.5, `muted on ${bg}`);
    }
    for (const fg of ["good", "bad", "warn", "link", "status-planned"]) atLeast(token(fg), token("surface"), 4.5, `${fg} on surface`);
    atLeast(token("frame-text"), token("frame"), 4.5, "navigation text on the frame");
    atLeast("#ffffff", token("frame-hover"), 4.5, "current navigation item");
    atLeast("#ffffff", token("good"), 4.5, "primary button text");
    atLeast("#ffffff", token("good-hover"), 4.5, "primary button text on hover");
  });

  it("UX02_focusRingFieldBordersAndCurrentBarMeetThreeToOne", () => {
    atLeast(token("focus"), token("surface"), 3, "focus ring on white");
    atLeast(token("focus"), token("frame"), 3, "focus ring on the frame");
    atLeast(token("field-border"), token("surface"), 3, "field and button borders on white");
    atLeast(token("field-border"), token("paper"), 3, "field borders on the page");
    atLeast(token("accent"), token("frame"), 3, "current-page bar on the frame");
  });

  it("UX02_statusTagsMeetAaContrast", () => {
    const rules = [...css.matchAll(/\.tag(?:\[data-tone="(\w+)"\])?\s*\{([^}]*)\}/g)];
    const pairs = rules
      .map(([, tone, body]) => [tone ?? "default", body.match(/[^-]color:\s*(#[0-9a-f]{6})/i)?.[1], body.match(/background:\s*(#[0-9a-f]{6})/i)?.[1]])
      .filter(([, fg, bg]) => fg && bg) as [string, string, string][];
    assert.deepEqual(pairs.map(([tone]) => tone).sort(), ["bad", "default", "good", "neutral", "warn"]);
    for (const [tone, fg, bg] of pairs) atLeast(fg, bg, 4.5, `tag ${tone}`);
  });
});
