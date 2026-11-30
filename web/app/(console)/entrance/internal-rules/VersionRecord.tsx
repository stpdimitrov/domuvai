import type { Schemas } from "@/lib/api/client";
import { dayShown } from "@/lib/houseRules";
import { sofiaTime } from "@/lib/sofia";

/** One version, on the page and in the form's answer alike: its number, text, adopting protocol and days, as the API answers them. */
// Rule: PM-GOV-017
export default function VersionRecord({ version }: { version: Schemas["HouseRulesVersion"] }) {
  return (
    <>
      <strong>Редакция № {version.number}</strong> · в сила от {dayShown(version.inForceFrom)}
      <div>Приета с {version.protocolRef} на {dayShown(version.adoptedOn)}</div>
      <div className="as-hint">Записана на {sofiaTime(version.recordedAt)} ч.</div>
      <div style={{ whiteSpace: "pre-wrap", margin: "6px 0 14px" }}>{version.text}</div>
    </>
  );
}
