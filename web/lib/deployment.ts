/**
 * The deployment's mode (WEB-101, Rule: PM-PMC-014): what the console shows of the professional manager — the firm's
 * mandate office, its delegation field, the register-entry form and the dashboard's register banner — follows the API's
 * GET /api/identity/deployment. Pure: no import but the list of offices, so it is tested on Node's own runner. The mode
 * is the API's: the web holds no setting of its own, and the API's 409 stays the guard on any form.
 */
import { FIRM, OFFICE } from "./mandate.ts";

type Read = { data?: unknown; response: { status: number } };

/** The feature that switches the professional manager on (`DeploymentFeature` in `Deployment.kt`). */
export const PROFESSIONAL_MANAGER = "PROFESSIONAL_MANAGER";

/**
 * Whether the console shows the professional manager's screens: false only when the API answered and named no
 * PROFESSIONAL_MANAGER feature (a self-managed deployment, no company). Unread (`null`, or a refusal) is shown as before:
 * hiding a firm's blocking banner on a failed read would be worse, and a self-managed API refuses the forms anyway.
 */
// Rule: PM-PMC-014
export function professional(read: Read | null): boolean {
  const said = read?.data as { features?: unknown } | undefined;
  if (!said || !Array.isArray(said.features)) return true;
  return said.features.includes(PROFESSIONAL_MANAGER);
}

/** The offices a mandate may be recorded for in this deployment: the firm's own (`PMC`) only where it is professional. */
// Rule: PM-PMC-014
export function officesIn(isProfessional: boolean): Record<string, string> {
  return isProfessional ? OFFICE : Object.fromEntries(Object.entries(OFFICE).filter(([body]) => body !== FIRM));
}
