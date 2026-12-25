/**
 * A statutory term as the API serves it (WEB-126), said in words. Pure, tested on Node's own runner. Every number,
 * source and reason is the API's: none is typed here.
 */
import type { components } from "./api/schema.d.ts";

type Stated = components["schemas"]["StatedTerm"];
type Coming = components["schemas"]["ComingTerm"];

/** "14 дни", "1 месец": the API's length in its unit. */
export const lengthIn = (length: number, unit: Stated["unit"]) =>
  `${length} ${unit === "DAYS" ? (length === 1 ? "ден" : "дни") : length === 1 ? "месец" : "месеца"}`;

/** The term in force, marked where the API says it is not confirmed. Rule: PM-REG-001, PM-REG-002, PM-PMC-002 */
// Rule: PM-REG-001, PM-REG-002, PM-PMC-002
export const termLine = (t: Stated) =>
  `${lengthIn(t.length, t.unit)} — ${t.source}${t.confirmed ? "" : " · непотвърден от юрист"}`;

/**
 * The ordinance's coming term: not in force, so never confirmed; its start is NOT_SET, said with the API's reason.
 */
// Rule: PM-REG-001, PM-REG-002, PM-PMC-002
export const comingLine = (c: Coming) =>
  `Предстои: ${lengthIn(c.length, c.unit)} — ${c.source} · непотвърден от юрист · началната дата не е определена (${c.startsWhen})`;
