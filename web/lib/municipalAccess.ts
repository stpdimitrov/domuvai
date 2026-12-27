/**
 * What the console sends to grant and end the municipality's access (WEB-149). Pure: types only, so it is tested on
 * Node's own runner. Who may, whether the party exists and which days are accepted are the API's (Rule: PM-SEC-001).
 */
import type { components } from "./api/schema.d.ts";

type Schemas = components["schemas"];
type Input = Record<string, string>;
type Refused = { refused: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const text = (input: Input, name: string) => (input[name] ?? "").trim();

const day = (iso: string) => iso.split("-").reverse().join(".");
export const ACCESS_STATUS: Record<string, string> = { ACTIVE: "в сила", UPCOMING: "предстои", ENDED: "приключил" };

/** One listed grant: its days and its status today, as the API returns them. */
// Rule: PM-SEC-001
export function grantLine(g: Schemas["MunicipalAccessGrant"]) {
  return [
    `от ${day(g.validFrom)}`, g.lastDay && `до ${day(g.lastDay)}`, g.endedLastDay && `приключен с последен ден ${day(g.endedLastDay)}`, ACCESS_STATUS[g.status] ?? g.status,
  ].filter(Boolean).join(" · ");
}

/** The grants offered to be ended: not over and with no end recorded — an end is recorded once. */
// Rule: PM-SEC-001
export const endable = (grants: Schemas["MunicipalAccessGrant"][]) => grants
  .filter((g) => g.status !== "ENDED" && !g.endedLastDay)
  .map((g) => ({ value: g.accessId, label: `лице ${g.partyId.slice(0, 8)} · ${grantLine(g)}` }));

// Rule: PM-SEC-001
export function grantOf(input: Input): Schemas["RecordMunicipalAccess"] | Refused {
  const partyId = text(input, "party"), validFrom = text(input, "validFrom");
  if (!UUID.test(partyId)) return { refused: "Посочете номера на лицето, на което се дава достъп." };
  if (!validFrom) return { refused: "Посочете първия ден на достъпа." };
  return { partyId, validFrom, lastDay: text(input, "lastDay") || undefined };
}

// Rule: PM-SEC-001
export function endingOf(input: Input): { accessId: string; body: Schemas["EndMunicipalAccess"] } | Refused {
  const accessId = text(input, "access"), lastDay = text(input, "lastDay");
  if (!UUID.test(accessId)) return { refused: "Изберете достъпа от списъка." };
  if (!lastDay) return { refused: "Посочете последния ден на достъпа." };
  return { accessId, body: { lastDay } };
}
