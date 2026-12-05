/**
 * The posting of an assembly's protocol (WEB-70, WEB-72): the day and the place as typed, and the posting as the API
 * answers it — to the write, and to the read of it. The posting is the notice that the minutes were drawn up (PM-GA-020), and the time to seek annulment of the
 * assembly's decisions runs from it (PM-GA-023): its last day is the API's — the web adds no days to anything. Pure:
 * no import but `statement` and `refusal`, themselves pure, so it is tested on Node's own runner.
 */
import { unanswered, type Refused } from "./refusal.ts";
import { day } from "./statement.ts";

/** A posting as the API answers it; `place` is absent on one entered before the place was asked. */
export type Posted = { postedOn: string; place?: string; annulmentCloses: string };

// Rule: PM-GA-020
export function postingOf(typed: { postedOn: string; place: string }): { postedOn: string; place: string } | { refused: string } {
  const [postedOn, place] = [typed.postedOn.trim(), typed.place.trim()];
  if (!postedOn) return { refused: "Посочете деня, в който протоколът е обявен." };
  if (!place) return { refused: "Посочете видимото и общодостъпно място, на което е поставено съобщението за изготвения протокол." };
  return { postedOn, place };
}

/** The posting the API answered with, each fact as it came: the day, the place and the last day to seek annulment. */
// Rule: PM-GA-020
// Rule: PM-GA-023
export function postedFacts(posted: Posted): [string, string][] {
  return [
    ["Протокол обявен", day(posted.postedOn)],
    ["Място на съобщението", posted.place ?? "—"],
    ["Обжалване до", day(posted.annulmentCloses)],
  ];
}

/**
 * What the API's read of the posting means to the page: the posting, to show; its 404 — the protocol is not posted yet,
 * so the form is [open]; or any other answer, or none, said in the API's words, with no form offered.
 */
// Rule: PM-GA-020
// Rule: PM-GA-023
// Rule: PM-SEC-001
export function postingRead(read: { ok: true; data: Posted } | { ok: false; by: Refused | null }): { posted?: Posted; open: boolean; failed?: string } {
  if (read.ok) return { posted: read.data, open: false };
  if (read.by?.status === 404) return { open: true };
  return { open: false, failed: unanswered(read.by, "обявяването на протокола") };
}
