/**
 * The main navigation (FND-18, PB-01). Which pages appear follows the selected membership's effective permissions
 * from /me (G-8, SEC-07). This only hides links people cannot use (UX-04 no-permission state); it never authorizes:
 * every page and API call checks again on the server.
 */
export type NavItem = { href: string; label: string };

const ITEMS: ReadonlyArray<NavItem & { needs?: string }> = [
  { href: "/dispatch", label: "Dispatch", needs: "loads.view" },
  { href: "/account", label: "Account" },
];

/**
 * @param permissions the selected membership's permissions, or null when no organization is selected yet (then
 *   every page is listed, because each page shows its own "choose an organization" state).
 */
export function mainNavigation(permissions: readonly string[] | null): NavItem[] {
  return ITEMS.filter((item) => !item.needs || permissions === null || permissions.includes(item.needs)).map(
    ({ href, label }) => ({ href, label }),
  );
}
