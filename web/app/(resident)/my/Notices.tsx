import { postedLines } from "@/lib/myBuilding";
import type { components } from "@/lib/api/schema";

/** The entrance's posted invitations and protocol notices, as the API serves them to every role there. */
// Rule: PM-GA-004, PM-GA-006, PM-GA-020, PM-SEC-002
export default function Notices({ posted }: { posted: components["schemas"]["PostedNoticesView"] }) {
  const notices = postedLines(posted);
  return (
    <>
      <h3>Покани за общо събрание</h3>
      {notices.invitations.length === 0 ? <p>Няма обявена покана.</p>
        : <ul>{notices.invitations.map((i) => <li key={i.key}><span>{i.when}<small className="rules-text">{i.agenda}</small></span></li>)}</ul>}
      <h3>Обявени протоколи</h3>
      {notices.protocols.length === 0 ? <p>Няма обявен протокол.</p>
        : <ul>{notices.protocols.map((p) => <li key={p.key}><span>{p.title}{p.decisions.map((d) => <small key={d}>{d}</small>)}</span></li>)}</ul>}
    </>
  );
}
