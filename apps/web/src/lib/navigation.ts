/**
 * The main navigation (FND-18, PB-01). Which pages appear follows the selected membership's effective permissions
 * from /me (G-8, SEC-07). This only hides links people cannot use (UX-04 no-permission state); it never authorizes:
 * every page and API call checks again on the server.
 */
export type NavItem = { href: string; label: string };

const ITEMS: ReadonlyArray<NavItem & { needs?: string }> = [
  { href: "/work", label: "Action required", needs: "loads.view" },
  { href: "/dispatch", label: "Dispatch", needs: "loads.view" },
  { href: "/account", label: "Account" },
];

/** The page everyone with a membership can open (the fallback after an organization switch). */
export const HOME_FOR_EVERYONE = "/account";

/**
 * @param permissions the selected membership's permissions, or null when no organization is selected yet (then
 *   every page is listed, because each page shows its own "choose an organization" state).
 */
export function mainNavigation(permissions: readonly string[] | null): NavItem[] {
  return ITEMS.filter((item) => !item.needs || permissions === null || permissions.includes(item.needs)).map(
    ({ href, label }) => ({ href, label }),
  );
}

/**
 * Where to land after switching organization: the requested page if the new membership's navigation lists it,
 * otherwise the page everyone can open. Only paths from the navigation are ever returned (no open redirect).
 */
export function landingAfterSwitch(requested: string, permissions: readonly string[]): string {
  return mainNavigation(permissions).some((item) => item.href === requested) ? requested : HOME_FOR_EVERYONE;
}
