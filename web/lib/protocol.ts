/**
 * The posting of an assembly's protocol (WEB-70): the day and the place as typed, and the posting as the API answers
 * it. The posting is the notice that the minutes were drawn up (PM-GA-020), and the time to seek annulment of the
 * assembly's decisions runs from it (PM-GA-023): its last day is the API's — the web adds no days to anything. Pure:
 * no import but `statement`, so it is tested on Node's own runner.
 */
import { day } from "./statement.ts";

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
export function postedFacts(posted: { postedOn: string; place?: string; annulmentCloses: string }): [string, string][] {
  return [
    ["Протокол обявен", day(posted.postedOn)],
    ["Място на съобщението", posted.place ?? "—"],
    ["Обжалване до", day(posted.annulmentCloses)],
  ];
}
